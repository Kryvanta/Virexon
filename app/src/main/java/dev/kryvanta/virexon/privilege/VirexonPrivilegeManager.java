// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.privilege;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.IBinder;

import com.winlator.cmod.BuildConfig;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import rikka.shizuku.Shizuku;

/**
 * 3-tier privilege layer for Virexon: Root (uid 0), Shizuku (uid 2000), and Non-Root.
 * Provides 1-tap Phantom Process Killer disabling and safe Root sysctl tuning.
 */
public final class VirexonPrivilegeManager {

    public enum Tier {
        ROOT("Root (uid 0)"),
        SHIZUKU("Shizuku (uid 2000)"),
        NONE("Non-Root");

        public final String label;

        Tier(String label) {
            this.label = label;
        }
    }

    public static final class PrivilegeSnapshot {
        public final Tier tier;
        public final boolean rootGranted;
        public final boolean shizukuRunning;
        public final boolean shizukuGranted;
        public final boolean phantomDisabled;
        public final String phantomDetail;

        public PrivilegeSnapshot(
                Tier tier,
                boolean rootGranted,
                boolean shizukuRunning,
                boolean shizukuGranted,
                boolean phantomDisabled,
                String phantomDetail
        ) {
            this.tier = tier;
            this.rootGranted = rootGranted;
            this.shizukuRunning = shizukuRunning;
            this.shizukuGranted = shizukuGranted;
            this.phantomDisabled = phantomDisabled;
            this.phantomDetail = phantomDetail;
        }
    }

    public static final int PERMISSION_REQUEST_CODE = 3001;
    public static final String SYSCTL_VM_MAX_MAP_COUNT_CMD = "sysctl -w vm.max_map_count=262144";
    public static final String DISABLE_PHANTOM_CMD =
            "device_config set_sync_disabled_for_tests persistent && "
                    + "device_config put activity_manager max_phantom_processes 2147483647 && "
                    + "settings put global settings_enable_monitor_phantom_procs false";
    private static final long PROBE_TIMEOUT_MS = 2000L;
    private static final long CMD_TIMEOUT_MS = 10000L;
    private static final long ROOT_CACHE_TTL_MS = 10_000L;

    private static volatile boolean initialized = false;
    private static volatile Boolean cachedRootGranted = null;
    private static volatile long cachedRootAtMs = 0L;
    private static Shizuku.UserServiceArgs userServiceArgs;
    private static final Object LOCK = new Object();
    private static IVirexonShellService boundService;
    private static CountDownLatch pendingLatch;
    private static final AtomicReference<Runnable> refreshCallback = new AtomicReference<>();

    private static final ServiceConnection CONNECTION = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            if (binder != null && binder.pingBinder()) {
                synchronized (LOCK) {
                    boundService = IVirexonShellService.Stub.asInterface(binder);
                    if (pendingLatch != null) {
                        pendingLatch.countDown();
                    }
                }
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            synchronized (LOCK) {
                boundService = null;
            }
        }
    };

    private static final Shizuku.OnBinderReceivedListener BINDER_RECEIVED = () -> notifyRefresh();
    private static final Shizuku.OnBinderDeadListener BINDER_DEAD = () -> {
        synchronized (LOCK) {
            boundService = null;
        }
        notifyRefresh();
    };
    private static final Shizuku.OnRequestPermissionResultListener PERM_LISTENER = (code, grantResult) -> {
        if (code == PERMISSION_REQUEST_CODE) {
            notifyRefresh();
        }
    };

    private VirexonPrivilegeManager() {
    }

    public static synchronized void init(Context context) {
        if (initialized || context == null) {
            return;
        }
        Context appCtx = context.getApplicationContext();
        int installedSec = 1;
        boolean debuggable = BuildConfig.DEBUG;
        try {
            PackageInfo pkgInfo = appCtx.getPackageManager().getPackageInfo(appCtx.getPackageName(), 0);
            installedSec = (int) (pkgInfo.lastUpdateTime / 1000L);
            debuggable = (appCtx.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        } catch (PackageManager.NameNotFoundException ignored) {
        }
        userServiceArgs = new Shizuku.UserServiceArgs(
                new ComponentName(appCtx.getPackageName(), VirexonShellService.class.getName()))
                .daemon(false)
                .processNameSuffix("shell")
                .debuggable(debuggable)
                .version(BuildConfig.VERSION_CODE * 31 + installedSec);
        try {
            Shizuku.addBinderReceivedListenerSticky(BINDER_RECEIVED);
            Shizuku.addBinderDeadListener(BINDER_DEAD);
            Shizuku.addRequestPermissionResultListener(PERM_LISTENER);
        } catch (Throwable ignored) {
        }
        initialized = true;
    }

    public static synchronized void release() {
        refreshCallback.set(null);
        unbindService();
        if (!initialized) {
            return;
        }
        try {
            Shizuku.removeBinderReceivedListener(BINDER_RECEIVED);
            Shizuku.removeBinderDeadListener(BINDER_DEAD);
            Shizuku.removeRequestPermissionResultListener(PERM_LISTENER);
        } catch (Throwable ignored) {
        }
        initialized = false;
    }

    public static void unbindService() {
        synchronized (LOCK) {
            boundService = null;
            pendingLatch = null;
        }
        if (userServiceArgs != null) {
            try {
                Shizuku.unbindUserService(userServiceArgs, CONNECTION, true);
            } catch (Throwable ignored) {
            }
        }
    }

    public static void setOnPrivilegeChangedListener(Runnable callback) {
        refreshCallback.set(callback);
    }

    private static void notifyRefresh() {
        Runnable r = refreshCallback.get();
        if (r != null) {
            r.run();
        }
    }

    public static Tier resolveTier(boolean rootGranted, boolean shizukuReady) {
        if (rootGranted) {
            return Tier.ROOT;
        }
        if (shizukuReady) {
            return Tier.SHIZUKU;
        }
        return Tier.NONE;
    }

    public static boolean parsePhantomDisabled(String maxProcRaw, String monitorRaw) {
        String mon = monitorRaw == null ? "" : monitorRaw.trim();
        if ("false".equalsIgnoreCase(mon)) {
            return true;
        }
        String max = maxProcRaw == null ? "" : maxProcRaw.trim();
        try {
            return Integer.parseInt(max) >= 256;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    public static boolean isRootGranted() {
        long now = System.currentTimeMillis();
        Boolean prev = cachedRootGranted;
        if (prev != null && (now - cachedRootAtMs) < ROOT_CACHE_TTL_MS) {
            return prev;
        }
        ShellProcessRunner.Result res = ShellProcessRunner.runSu("id", PROBE_TIMEOUT_MS, "virexon-su");
        boolean granted = res.exitCode == 0 && res.stdout.contains("uid=0");
        cachedRootGranted = granted;
        cachedRootAtMs = now;
        return granted;
    }

    public static boolean isShizukuRunning() {
        try {
            return Shizuku.pingBinder() && !Shizuku.isPreV11();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isShizukuGranted() {
        try {
            return isShizukuRunning()
                    && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void requestShizukuPermission() {
        try {
            if (isShizukuRunning() && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(PERMISSION_REQUEST_CODE);
            }
        } catch (Throwable ignored) {
        }
    }

    public static PrivilegeSnapshot probe() {
        boolean rootOk = isRootGranted();
        boolean shizukuUp = isShizukuRunning();
        boolean shizukuOk = isShizukuGranted();
        Tier tier = resolveTier(rootOk, shizukuOk);
        boolean phantomDisabled = false;
        String detail = tier == Tier.NONE ? "Non-Root" : tier.label;
        if (tier != Tier.NONE) {
            ShellProcessRunner.Result maxRes = execPrivileged("device_config get activity_manager max_phantom_processes");
            ShellProcessRunner.Result monRes = execPrivileged("settings get global settings_enable_monitor_phantom_procs");
            if (maxRes.exitCode == 0 || monRes.exitCode == 0) {
                phantomDisabled = parsePhantomDisabled(maxRes.stdout, monRes.stdout);
                detail = phantomDisabled
                        ? "Phantom Killer: Off"
                        : "Phantom Killer: On (max=" + (maxRes.stdout.isEmpty() ? "32" : maxRes.stdout) + ")";
            }
        }
        return new PrivilegeSnapshot(tier, rootOk, shizukuUp, shizukuOk, phantomDisabled, detail);
    }

    public static PrivilegeSnapshot disablePhantomProcessKiller() {
        ShellProcessRunner.Result res = execPrivileged(DISABLE_PHANTOM_CMD);
        PrivilegeSnapshot snap = probe();
        if (res.exitCode != 0 && !snap.phantomDisabled) {
            return new PrivilegeSnapshot(
                    snap.tier,
                    snap.rootGranted,
                    snap.shizukuRunning,
                    snap.shizukuGranted,
                    false,
                    res.stderr.isEmpty() ? "exit=" + res.exitCode : res.stderr
            );
        }
        return snap;
    }

    public static boolean applyRootRuntimeBoost() {
        if (!isRootGranted()) {
            return false;
        }
        ShellProcessRunner.Result res = ShellProcessRunner.runSu(
                SYSCTL_VM_MAX_MAP_COUNT_CMD, PROBE_TIMEOUT_MS, "virexon-su");
        return res.exitCode == 0;
    }

    private static ShellProcessRunner.Result execPrivileged(String command) {
        if (isRootGranted()) {
            return ShellProcessRunner.runSu(command, CMD_TIMEOUT_MS, "virexon-su");
        }
        if (isShizukuGranted()) {
            return execShizuku(command, CMD_TIMEOUT_MS);
        }
        return new ShellProcessRunner.Result(-2, "", "No Root or Shizuku privilege");
    }

    private static ShellProcessRunner.Result execShizuku(String command, long timeoutMs) {
        try {
            IVirexonShellService svc = getOrBindShizukuService();
            if (svc == null) {
                return new ShellProcessRunner.Result(-2, "", "Could not bind VirexonShellService");
            }
            String encoded = svc.exec(command, timeoutMs);
            if (encoded == null) {
                return new ShellProcessRunner.Result(-2, "", "Null response");
            }
            String[] parts = encoded.split("\u0000", 3);
            int code = parts.length > 0 ? parseIntSafe(parts[0], -2) : -2;
            String out = parts.length > 1 ? parts[1] : "";
            String err = parts.length > 2 ? parts[2] : "";
            return new ShellProcessRunner.Result(code, out, err);
        } catch (Throwable t) {
            return new ShellProcessRunner.Result(-2, "", t.getMessage() != null ? t.getMessage() : "Shizuku error");
        }
    }

    private static IVirexonShellService getOrBindShizukuService() throws InterruptedException {
        if (userServiceArgs == null) {
            return null;
        }
        CountDownLatch latch;
        synchronized (LOCK) {
            if (boundService != null && boundService.asBinder().pingBinder()) {
                return boundService;
            }
            boundService = null;
            if (pendingLatch == null || pendingLatch.getCount() == 0) {
                pendingLatch = new CountDownLatch(1);
                Shizuku.bindUserService(userServiceArgs, CONNECTION);
            }
            latch = pendingLatch;
        }
        boolean attached = latch.await(8000L, TimeUnit.MILLISECONDS);
        synchronized (LOCK) {
            if (pendingLatch == latch) {
                pendingLatch = null;
            }
            if (!attached && boundService == null && userServiceArgs != null) {
                try {
                    Shizuku.unbindUserService(userServiceArgs, CONNECTION, false);
                } catch (Throwable ignored) {
                }
            }
            return boundService;
        }
    }

    private static int parseIntSafe(String raw, int fallback) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }
}
