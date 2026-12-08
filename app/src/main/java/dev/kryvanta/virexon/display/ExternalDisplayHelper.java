// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.display;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.Window;
import android.view.WindowManager;

import com.winlator.cmod.VirexonVmDisplayActivity;

import java.lang.reflect.Method;
import java.util.Locale;

import dev.kryvanta.virexon.privilege.ShellProcessRunner;
import dev.kryvanta.virexon.privilege.VirexonPrivilegeManager;

/**
 * Detects physical external monitors (HDMI / USB-C DP) and wireless displays,
 * skipping built-in phone/foldable displays and virtual OEM overlays.
 */
public final class ExternalDisplayHelper {

    private static final String TAG = "VirexonExtDisplay";
    public static final int TYPE_INTERNAL = 1;
    public static final int TYPE_EXTERNAL = 2;
    public static final int TYPE_WIFI = 3;
    public static final int TYPE_VIRTUAL = 5;

    private static final Method GET_TYPE_METHOD = resolveGetTypeMethod();

    private ExternalDisplayHelper() {}

    private static Method resolveGetTypeMethod() {
        try {
            return Display.class.getMethod("getType");
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static int getCurrentDisplayId(Context context) {
        if (context == null) return Display.DEFAULT_DISPLAY;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                Display d = context.getDisplay();
                if (d != null) return d.getDisplayId();
            } catch (Throwable ignored) {
            }
        }
        try {
            WindowManager wm = context.getSystemService(WindowManager.class);
            if (wm != null) {
                Display d = wm.getDefaultDisplay();
                if (d != null) return d.getDisplayId();
            }
        } catch (Throwable ignored) {
        }
        return Display.DEFAULT_DISPLAY;
    }

    public static Display findAnyExternalDisplay(Context context) {
        return findExternalDisplayInternal(context, false);
    }

    public static Display findExternalDisplay(Context context) {
        return findExternalDisplayInternal(context, true);
    }

    private static Display findExternalDisplayInternal(Context context, boolean skipCurrentDisplay) {
        if (context == null) return null;
        DisplayManager dm = context.getSystemService(DisplayManager.class);
        if (dm == null) return null;
        int currentId = skipCurrentDisplay ? getCurrentDisplayId(context) : Display.DEFAULT_DISPLAY;

        Display[] displays = dm.getDisplays();
        if (displays != null) {
            for (Display d : displays) {
                if (d == null || d.getDisplayId() == Display.DEFAULT_DISPLAY) continue;
                if (skipCurrentDisplay && d.getDisplayId() == currentId) continue;
                if (d.getState() == Display.STATE_OFF) continue;
                if (isExternalDisplayType(typeOf(d), d.getFlags(), d.getName())) {
                    return d;
                }
            }
        }

        Display[] presDisplays = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
        if (presDisplays != null) {
            for (Display d : presDisplays) {
                if (d == null || d.getDisplayId() == Display.DEFAULT_DISPLAY) continue;
                if (skipCurrentDisplay && d.getDisplayId() == currentId) continue;
                if (d.getState() == Display.STATE_OFF) continue;
                Integer type = typeOf(d);
                if (type != null && (type == TYPE_INTERNAL || type == TYPE_VIRTUAL)) continue;
                if ("Desktop".equals(d.getName())) continue;
                return d;
            }
        }
        return null;
    }

    public static String describeDisplay(Display display) {
        if (display == null) return "";
        String name = display.getName();
        if (name == null || name.trim().isEmpty()) {
            name = "External #" + display.getDisplayId();
        }
        Display.Mode mode = display.getMode();
        if (mode != null) {
            return String.format(
                    Locale.US,
                    "%s (%dx%d @ %.0fHz)",
                    name,
                    mode.getPhysicalWidth(),
                    mode.getPhysicalHeight(),
                    mode.getRefreshRate()
            );
        }
        return name;
    }

    public static boolean launchActivityOnDisplay(Context context, Intent intent, int displayId) {
        if (context == null || intent == null || displayId == Display.DEFAULT_DISPLAY) {
            return false;
        }
        try {
            Intent launchIntent = new Intent(intent);
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ActivityManager am = context.getSystemService(ActivityManager.class);
                if (am != null && !am.isActivityStartAllowedOnDisplay(context, displayId, launchIntent)) {
                    Log.w(TAG, "Activity start not allowed on display #" + displayId);
                    return false;
                }
            }
            ActivityOptions options = ActivityOptions.makeBasic();
            options.setLaunchDisplayId(displayId);
            context.startActivity(launchIntent, options.toBundle());
            return true;
        } catch (SecurityException se) {
            Log.w(TAG, "SecurityException launching on display #" + displayId, se);
            return false;
        } catch (Exception e) {
            Log.w(TAG, "Failed launching on display #" + displayId, e);
            return false;
        }
    }

    public static void launchActivityOnDisplayWithFallback(
            Context context,
            Intent intent,
            int displayId,
            Runnable onFailed
    ) {
        if (launchActivityOnDisplay(context, intent, displayId)) {
            return;
        }
        final Handler mainHandler = new Handler(Looper.getMainLooper());
        if (context == null || intent == null) {
            if (onFailed != null) mainHandler.post(onFailed);
            return;
        }
        ComponentName component = intent.getComponent();
        if (component == null) {
            if (onFailed != null) mainHandler.post(onFailed);
            return;
        }
        final String compStr = component.flattenToShortString();
        final String vmId = intent.getStringExtra(VirexonVmDisplayActivity.EXTRA_VM_ID);
        final int containerId = intent.getIntExtra("container_id", -1);

        Thread t = new Thread(() -> {
            boolean ok = false;
            if (VirexonPrivilegeManager.isRootGranted() || VirexonPrivilegeManager.isShizukuGranted()) {
                StringBuilder cmd = new StringBuilder();
                cmd.append("am start --display ").append(displayId)
                        .append(" --windowingMode 1 -n ").append(shellQuote(compStr));
                if (vmId != null && !vmId.isEmpty()) {
                    cmd.append(" --es ").append(VirexonVmDisplayActivity.EXTRA_VM_ID)
                            .append(' ').append(shellQuote(vmId));
                }
                if (containerId >= 0) {
                    cmd.append(" --ei container_id ").append(containerId);
                }
                ShellProcessRunner.Result res = VirexonPrivilegeManager.execPrivileged(cmd.toString());
                String combined = (res.stdout + " " + res.stderr).trim();
                ok = res.exitCode == 0 && !combined.contains("Error") && !combined.contains("SecurityException");
                if (!ok) {
                    Log.w(TAG, "Privileged am start failed on display #" + displayId + ": " + combined);
                }
            }
            if (!ok && onFailed != null) {
                mainHandler.post(onFailed);
            }
        }, "VirexonExtLaunch");
        t.setDaemon(true);
        t.start();
    }

    private static String shellQuote(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\"'\"'") + "'";
    }

    public static DisplayManager.DisplayListener registerListener(Context context, Runnable onChanged) {
        DisplayManager dm = context.getSystemService(DisplayManager.class);
        if (dm == null || onChanged == null) return null;
        DisplayManager.DisplayListener listener = new DisplayManager.DisplayListener() {
            @Override
            public void onDisplayAdded(int displayId) {
                onChanged.run();
            }

            @Override
            public void onDisplayRemoved(int displayId) {
                onChanged.run();
            }

            @Override
            public void onDisplayChanged(int displayId) {
                onChanged.run();
            }
        };
        dm.registerDisplayListener(listener, new Handler(Looper.getMainLooper()));
        return listener;
    }

    public static void unregisterListener(Context context, DisplayManager.DisplayListener listener) {
        if (listener == null) return;
        DisplayManager dm = context.getSystemService(DisplayManager.class);
        if (dm != null) {
            dm.unregisterDisplayListener(listener);
        }
    }

    private static Integer typeOf(Display display) {
        if (GET_TYPE_METHOD == null) return null;
        try {
            Object val = GET_TYPE_METHOD.invoke(display);
            return (val instanceof Integer) ? (Integer) val : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean isExternalDisplayType(Integer type, int flags, String name) {
        if (type != null) {
            return type == TYPE_EXTERNAL || type == TYPE_WIFI;
        }
        boolean isPresentation = (flags & Display.FLAG_PRESENTATION) != 0;
        return isPresentation && !"Desktop".equals(name);
    }

    public static Display resolveWindowDisplay(Context context) {
        if (context == null) return null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                Display d = context.getDisplay();
                if (d != null) return d;
            } catch (Throwable ignored) {
            }
        }
        try {
            WindowManager wm = context.getSystemService(WindowManager.class);
            if (wm != null) return wm.getDefaultDisplay();
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static void applyOptimalDisplayMode(Window window, Display display) {
        if (window == null || display == null) return;
        try {
            Display.Mode[] modes = display.getSupportedModes();
            if (modes == null || modes.length == 0) return;

            Display.Mode bestHighRefresh = null;
            Display.Mode bestAny = null;
            for (Display.Mode m : modes) {
                if (m == null || m.getPhysicalWidth() <= 0 || m.getPhysicalHeight() <= 0) continue;
                if (m.getRefreshRate() >= 58f) {
                    if (bestHighRefresh == null || isBetterMode(m, bestHighRefresh)) {
                        bestHighRefresh = m;
                    }
                }
                if (bestAny == null || isBetterMode(m, bestAny)) {
                    bestAny = m;
                }
            }
            Display.Mode chosen = bestHighRefresh != null ? bestHighRefresh : bestAny;
            if (chosen == null) return;

            WindowManager.LayoutParams lp = window.getAttributes();
            if (lp.preferredDisplayModeId != chosen.getModeId()) {
                lp.preferredDisplayModeId = chosen.getModeId();
                window.setAttributes(lp);
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isBetterMode(Display.Mode candidate, Display.Mode current) {
        int hzCmp = Float.compare(candidate.getRefreshRate(), current.getRefreshRate());
        if (hzCmp != 0) {
            return hzCmp > 0;
        }
        boolean candFhd = candidate.getPhysicalWidth() <= 1920 && candidate.getPhysicalHeight() <= 1080;
        boolean currFhd = current.getPhysicalWidth() <= 1920 && current.getPhysicalHeight() <= 1080;
        if (candFhd != currFhd) {
            return candFhd;
        }
        long candPixels = (long) candidate.getPhysicalWidth() * candidate.getPhysicalHeight();
        long currPixels = (long) current.getPhysicalWidth() * current.getPhysicalHeight();
        return candFhd ? candPixels > currPixels : candPixels < currPixels;
    }
}
