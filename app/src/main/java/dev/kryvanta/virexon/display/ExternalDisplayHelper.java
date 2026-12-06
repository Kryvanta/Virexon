// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.display;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;

import java.lang.reflect.Method;

/**
 * Detects physical external monitors (HDMI / USB-C DP) and wireless displays,
 * skipping built-in phone/foldable displays and virtual OEM overlays.
 */
public final class ExternalDisplayHelper {

    public static final int TYPE_EXTERNAL = 2;
    public static final int TYPE_WIFI = 3;

    private static final Method GET_TYPE_METHOD = resolveGetTypeMethod();

    private ExternalDisplayHelper() {}

    private static Method resolveGetTypeMethod() {
        try {
            return Display.class.getMethod("getType");
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Display findExternalDisplay(Context context) {
        DisplayManager dm = context.getSystemService(DisplayManager.class);
        if (dm == null) return null;
        Display[] displays = dm.getDisplays();
        for (Display d : displays) {
            if (d.getDisplayId() != Display.DEFAULT_DISPLAY
                    && isExternalDisplayType(typeOf(d), d.getFlags(), d.getName())) {
                return d;
            }
        }
        return null;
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
}
