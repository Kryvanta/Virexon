// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.update;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import com.winlator.cmod.BuildConfig;
import com.winlator.cmod.R;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Checks GitHub Releases (Kryvanta/Virexon) at launch and on return (at most hourly) or on demand,
 * downloads the release APK safely, and opens Android's package installer via FileProvider.
 */
public final class VirexonUpdateChecker {

    public static final String REPO = "Kryvanta/Virexon";
    private static final String API = "https://api.github.com/repos/" + REPO + "/releases/latest";
    private static final String LATEST_PAGE = "https://github.com/" + REPO + "/releases/latest";
    private static final String PREFS = "virexon_updates";
    private static final String KEY_AUTO = "auto";
    private static final String KEY_LAST = "last_check";
    private static final String KEY_DISMISSED = "dismissed";
    private static final String USER_AGENT = "Virexon";

    public static final class Release {
        public final String version;
        public final String page;
        public final String apk;

        public Release(String version, String page, String apk) {
            this.version = version;
            this.page = page;
            this.apk = apk;
        }
    }

    public interface Listener {
        void onUpdateStateChanged();
    }

    private static final VirexonUpdateChecker INSTANCE = new VirexonUpdateChecker();

    public static VirexonUpdateChecker getInstance() {
        return INSTANCE;
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "VirexonUpdate");
        t.setDaemon(true);
        return t;
    });
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();

    private volatile boolean initialized = false;
    private volatile boolean checking = false;
    private volatile boolean downloading = false;
    private volatile boolean installing = false;
    private volatile int downloadPercent = 0;
    private volatile boolean automatic = true;
    private volatile String dismissedVersion = null;
    private volatile String lastResult = null;
    private volatile Release available = null;

    private VirexonUpdateChecker() {}

    public String getCurrentVersion() {
        return BuildConfig.VERSION_NAME;
    }

    public Release getAvailable() {
        return available;
    }

    public boolean isChecking() {
        return checking;
    }

    public boolean isBusyInstalling() {
        return downloading || installing;
    }

    public boolean isAutomatic() {
        return automatic;
    }

    public String getDismissedVersion() {
        return dismissedVersion;
    }

    public String getLastResult() {
        return lastResult;
    }

    public String getStepText(Context context) {
        if (downloading) {
            return context.getString(R.string.update_downloading, downloadPercent);
        }
        if (installing) {
            return context.getString(R.string.update_installing);
        }
        return null;
    }

    public void addListener(Listener listener) {
        if (listener != null) {
            listeners.addIfAbsent(listener);
        }
    }

    public void removeListener(Listener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    public synchronized void init(Context context) {
        if (initialized) return;
        initialized = true;
        SharedPreferences p = prefs(context);
        automatic = p.getBoolean(KEY_AUTO, true);
        dismissedVersion = p.getString(KEY_DISMISSED, null);
    }

    public void setAutomatic(Context context, boolean on) {
        init(context);
        automatic = on;
        prefs(context).edit().putBoolean(KEY_AUTO, on).apply();
        notifyListeners();
    }

    public void dismiss(Context context, String version) {
        init(context);
        dismissedVersion = version;
        prefs(context).edit().putString(KEY_DISMISSED, version).apply();
        notifyListeners();
    }

    public void checkIfDue(Context context) {
        init(context);
        if (!automatic) return;
        long last = prefs(context).getLong(KEY_LAST, 0L);
        if (System.currentTimeMillis() - last > 3_600_000L) {
            check(context, false);
        }
    }

    public void check(Context context, boolean userAsked) {
        init(context);
        if (checking) return;
        checking = true;
        final Context app = context.getApplicationContext();
        notifyListeners();
        executor.execute(() -> {
            Release release = fromApi();
            if (release == null) {
                release = fromRedirect();
            }
            final Release found = release;
            mainHandler.post(() -> {
                checking = false;
                if (found == null) {
                    lastResult = app.getString(R.string.update_unreachable);
                    if (userAsked) toast(app, lastResult);
                    notifyListeners();
                    return;
                }
                prefs(app).edit().putLong(KEY_LAST, System.currentTimeMillis()).apply();
                String cur = getCurrentVersion();
                if (isNewer(found.version, cur)) {
                    boolean isNew = available == null || !found.version.equals(available.version);
                    available = found;
                    lastResult = app.getString(R.string.update_available, found.version);
                    if (isNew || userAsked) toast(app, lastResult);
                } else {
                    available = null;
                    lastResult = app.getString(R.string.update_latest, cur);
                    if (userAsked) toast(app, lastResult);
                }
                notifyListeners();
            });
        });
    }

    public void download(Context context) {
        final Release release = available;
        if (release == null || isBusyInstalling()) return;
        final Context app = context.getApplicationContext();
        if (release.apk == null || release.apk.isEmpty()) {
            openUrl(app, release.page);
            return;
        }
        downloading = true;
        installing = false;
        downloadPercent = 0;
        toast(app, app.getString(R.string.update_downloading_toast, release.version));
        notifyListeners();

        executor.execute(() -> {
            File updatesDir = new File(app.getCacheDir(), "updates");
            if (!updatesDir.exists()) updatesDir.mkdirs();
            File[] existing = updatesDir.listFiles();
            if (existing != null) {
                for (File old : existing) {
                    String n = old.getName();
                    if (n.endsWith(".apk") || n.endsWith(".part")) {
                        old.delete();
                    }
                }
            }
            File partFile = new File(updatesDir, "Virexon-" + release.version + ".apk.part");
            File apkFile = new File(updatesDir, "Virexon-" + release.version + ".apk");
            String errorMsg = null;
            HttpURLConnection conn = null;
            try {
                URL url = new URL(release.apk);
                int hops = 0;
                while (true) {
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setConnectTimeout(15_000);
                    conn.setReadTimeout(30_000);
                    conn.setInstanceFollowRedirects(false);
                    conn.setRequestProperty("User-Agent", USER_AGENT);
                    int code = conn.getResponseCode();
                    if (code >= 300 && code <= 399 && hops++ < 5) {
                        String location = conn.getHeaderField("Location");
                        if (location == null || location.isEmpty()) {
                            throw new IllegalStateException("Missing redirect Location");
                        }
                        URL nextUrl = new URL(url, location);
                        if (!"https".equalsIgnoreCase(nextUrl.getProtocol())) {
                            throw new IllegalArgumentException("Refusing non-HTTPS redirect");
                        }
                        conn.disconnect();
                        conn = null;
                        url = nextUrl;
                        continue;
                    }
                    if (code != 200) {
                        throw new IllegalStateException("HTTP " + code);
                    }
                    break;
                }

                long total = conn.getContentLengthLong();
                try (InputStream in = conn.getInputStream();
                     FileOutputStream out = new FileOutputStream(partFile, false)) {
                    byte[] buf = new byte[64 * 1024];
                    long done = 0L;
                    int lastPct = -1;
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        out.write(buf, 0, n);
                        done += n;
                        if (total > 0) {
                            int pct = (int) Math.min(100L, (done * 100L) / total);
                            if (pct != lastPct) {
                                lastPct = pct;
                                downloadPercent = pct;
                                notifyListeners();
                            }
                        }
                    }
                    out.flush();
                }
                if (apkFile.exists()) apkFile.delete();
                if (!partFile.renameTo(apkFile)) {
                    throw new IllegalStateException("Cannot finalize update APK");
                }
            } catch (Exception e) {
                errorMsg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            } finally {
                if (conn != null) conn.disconnect();
            }

            final String finalErr = errorMsg;
            mainHandler.post(() -> {
                downloading = false;
                if (finalErr != null) {
                    installing = false;
                    partFile.delete();
                    apkFile.delete();
                    toast(app, app.getString(R.string.update_download_failed, finalErr));
                    notifyListeners();
                    return;
                }
                installing = true;
                notifyListeners();
                install(app, apkFile);
                installing = false;
                notifyListeners();
            });
        });
    }

    private static Release fromApi() {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(API).openConnection();
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(15_000);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("User-Agent", USER_AGENT);
            if (conn.getResponseCode() != 200) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
            }
            JSONObject json = new JSONObject(sb.toString());
            String tag = json.getString("tag_name");
            String page = json.getString("html_url");
            String apk = null;
            JSONArray assets = json.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.getJSONObject(i);
                    String name = a.optString("name", "").toLowerCase();
                    if (name.endsWith(".apk")) {
                        String dl = a.optString("browser_download_url", "");
                        if (!dl.isEmpty()) {
                            apk = dl;
                            break;
                        }
                    }
                }
            }
            return new Release(stripV(tag), page, apk);
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static Release fromRedirect() {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(LATEST_PAGE).openConnection();
            conn.setRequestMethod("HEAD");
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(15_000);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            String location = conn.getHeaderField("Location");
            if (location == null || !location.contains("/releases/tag/")) return null;
            int slash = location.lastIndexOf('/');
            if (slash < 0 || slash + 1 >= location.length()) return null;
            String tag = location.substring(slash + 1);
            String version = stripV(tag);
            String apk = "https://github.com/" + REPO + "/releases/download/" + tag + "/Virexon-" + version + ".apk";
            return new Release(version, location, apk);
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static void install(Context context, File apk) {
        try {
            Uri uri = FileProvider.getUriForFile(context, context.getPackageName() + ".tileprovider", apk);
            Intent intent = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        } catch (Exception e) {
            toast(context, context.getString(R.string.update_install_failed));
        }
    }

    public static void openUrl(Context context, String url) {
        try {
            context.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) {
        }
    }

    public static boolean isNewer(String a, String than) {
        int[] x = parseParts(stripV(a));
        int[] y = parseParts(stripV(than));
        int len = Math.max(x.length, y.length);
        for (int i = 0; i < len; i++) {
            int p = i < x.length ? x[i] : 0;
            int q = i < y.length ? y[i] : 0;
            if (p != q) return p > q;
        }
        return false;
    }

    private static int[] parseParts(String version) {
        if (version == null || version.isEmpty()) return new int[] { 0 };
        String[] raw = version.split("\\.");
        int[] out = new int[raw.length];
        for (int i = 0; i < raw.length; i++) {
            StringBuilder digits = new StringBuilder();
            for (int j = 0; j < raw[i].length(); j++) {
                char c = raw[i].charAt(j);
                if (Character.isDigit(c)) digits.append(c);
                else break;
            }
            out[i] = digits.length() > 0 ? Integer.parseInt(digits.toString()) : 0;
        }
        return out;
    }

    private static String stripV(String v) {
        if (v == null) return "";
        return v.startsWith("v") || v.startsWith("V") ? v.substring(1) : v;
    }

    private void notifyListeners() {
        mainHandler.post(() -> {
            for (Listener l : listeners) {
                l.onUpdateStateChanged();
            }
        });
    }

    private static void toast(Context context, String text) {
        Toast.makeText(context, text, Toast.LENGTH_LONG).show();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
