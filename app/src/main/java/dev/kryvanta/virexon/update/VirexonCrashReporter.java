// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.update;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.ApplicationExitInfo;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;

import com.winlator.cmod.BuildConfig;
import com.winlator.cmod.R;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Records uncaught JVM/Java crashes and Android 11+ native/ANR process exits locally,
 * offering a one-time GitHub issue prompt on the next launch. Nothing is sent automatically.
 */
public final class VirexonCrashReporter {

    private static final String FILE = "last-crash.txt";
    private static final String PREFS = "virexon_updates";
    private static final String KEY_EXIT_SEEN = "exit_seen";
    private static final int MAX_REPORT = 6000;
    private static final int MAX_IN_URL = 3000;

    private static volatile boolean installed = false;

    private VirexonCrashReporter() {}

    public static void install(Context context) {
        if (installed) return;
        installed = true;
        final File file = new File(context.getApplicationContext().getFilesDir(), FILE);
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try (FileOutputStream fos = new FileOutputStream(file, false)) {
                fos.write(describe(thread, error).getBytes(StandardCharsets.UTF_8));
                fos.flush();
            } catch (Exception ignored) {
            }
            if (previous != null) {
                previous.uncaughtException(thread, error);
            }
        });
    }

    public static String takeLastReport(Context context) {
        Context app = context.getApplicationContext();
        File file = new File(app.getFilesDir(), FILE);
        String report = null;
        if (file.isFile()) {
            try {
                report = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            } catch (Exception ignored) {
            }
            file.delete();
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            SharedPreferences prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            long lastSeen = prefs.getLong(KEY_EXIT_SEEN, 0L);
            ActivityManager am = app.getSystemService(ActivityManager.class);
            ApplicationExitInfo exit = null;
            if (am != null) {
                try {
                    List<ApplicationExitInfo> list = am.getHistoricalProcessExitReasons(app.getPackageName(), 0, 1);
                    if (list != null && !list.isEmpty()) {
                        exit = list.get(0);
                    }
                } catch (Exception ignored) {
                }
            }
            if (lastSeen == 0L) {
                prefs.edit().putLong(KEY_EXIT_SEEN, exit != null ? exit.getTimestamp() : System.currentTimeMillis()).apply();
            } else if (exit != null && exit.getTimestamp() > lastSeen) {
                prefs.edit().putLong(KEY_EXIT_SEEN, exit.getTimestamp()).apply();
                String kind = null;
                switch (exit.getReason()) {
                    case ApplicationExitInfo.REASON_CRASH_NATIVE:
                        kind = "Native crash";
                        break;
                    case ApplicationExitInfo.REASON_ANR:
                        kind = "Not responding (ANR)";
                        break;
                    case ApplicationExitInfo.REASON_CRASH:
                        if (report == null) kind = "Crash";
                        break;
                    case ApplicationExitInfo.REASON_LOW_MEMORY:
                        kind = "Closed by Android: low memory";
                        break;
                    default:
                        break;
                }
                if (kind != null && report == null) {
                    report = "Exception: " + kind + "\n"
                            + "Time: " + formatTime(exit.getTimestamp()) + "\n"
                            + "Virexon: " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")\n"
                            + "Device: " + deviceSummary() + "\n"
                            + "Status: " + exit.getStatus() + "\n"
                            + "Description: " + (exit.getDescription() != null ? exit.getDescription() : "") + "\n"
                            + "Memory sample: PSS " + exit.getPss() + " kB, RSS " + exit.getRss() + " kB\n";
                }
            }
        }
        if (report == null || report.trim().isEmpty()) {
            return null;
        }
        return report.length() > MAX_REPORT ? report.substring(0, MAX_REPORT) + "\n..." : report;
    }

    public static void offerCrashReport(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        String report = takeLastReport(activity);
        if (report == null) return;
        new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Virexon")
                .setMessage(activity.getString(R.string.crash_notice))
                .setPositiveButton(R.string.crash_send, (d, w) ->
                        VirexonUpdateChecker.openUrl(activity, issueUrl(report)))
                .setNegativeButton(R.string.crash_copy, (d, w) -> {
                    ClipboardManager cm = activity.getSystemService(ClipboardManager.class);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("Virexon crash", report));
                    }
                })
                .setNeutralButton(R.string.ok, null)
                .show();
    }

    public static String deviceSummary() {
        return Build.MANUFACTURER + " " + Build.MODEL + " (" + Build.DEVICE + ") - Android "
                + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")";
    }

    public static String issueUrl(String report) {
        String clipped = report.length() > MAX_IN_URL ? report.substring(0, MAX_IN_URL) + "\n..." : report;
        String firstException = "";
        for (String line : report.split("\n")) {
            if (line.startsWith("Exception:")) {
                String trimmed = line.substring("Exception:".length()).trim();
                firstException = trimmed.length() > 80 ? trimmed.substring(0, 80) : trimmed;
                break;
            }
        }
        String title = "[Crash] Virexon " + BuildConfig.VERSION_NAME
                + (!firstException.isEmpty() ? " - " + firstException : "");
        String body = "**Virexon:** " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")\n"
                + "**Thiết bị / Device:** " + deviceSummary() + "\n"
                + "**Lúc đó đang làm gì? / What were you doing?**\n\n\n"
                + "```\n" + clipped + "\n```";
        return Uri.parse("https://github.com/" + VirexonUpdateChecker.REPO + "/issues/new")
                .buildUpon()
                .appendQueryParameter("title", title)
                .appendQueryParameter("labels", "bug")
                .appendQueryParameter("body", body)
                .build()
                .toString();
    }

    public static String bugReportUrl() {
        String body = "**Virexon:** " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")\n"
                + "**Thiết bị / Device:** " + deviceSummary() + "\n"
                + "**Mô tả lỗi / Description:**\n\n";
        return Uri.parse("https://github.com/" + VirexonUpdateChecker.REPO + "/issues/new")
                .buildUpon()
                .appendQueryParameter("title", "[Bug] Virexon " + BuildConfig.VERSION_NAME)
                .appendQueryParameter("labels", "bug")
                .appendQueryParameter("body", body)
                .build()
                .toString();
    }

    private static String describe(Thread thread, Throwable error) {
        StringWriter sw = new StringWriter();
        error.printStackTrace(new PrintWriter(sw));
        return "Exception: " + error.getClass().getName() + ": " + (error.getMessage() != null ? error.getMessage() : "") + "\n"
                + "Thread: " + thread.getName() + "\n"
                + "Time: " + formatTime(System.currentTimeMillis()) + "\n"
                + "Virexon: " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")\n"
                + "Device: " + deviceSummary() + "\n\n"
                + sw;
    }

    private static String formatTime(long millis) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(new Date(millis));
    }
}
