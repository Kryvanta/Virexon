// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.util.Log;

import java.util.Locale;

/**
 * Lightweight device telemetry and 48 C thermal guard classifier for Virexon VM and HUD display.
 */
public final class VirexonTelemetry {

    public enum ThermalLevel {
        NORMAL,
        WARM,
        HOT
    }

    public static final class Snapshot {
        public final long ramUsedMb;
        public final long ramTotalMb;
        public final Float batteryTempC;
        public final Integer batteryPct;
        public final ThermalLevel thermalLevel;

        public Snapshot(
                long ramUsedMb,
                long ramTotalMb,
                Float batteryTempC,
                Integer batteryPct,
                ThermalLevel thermalLevel
        ) {
            this.ramUsedMb = ramUsedMb;
            this.ramTotalMb = ramTotalMb;
            this.batteryTempC = batteryTempC;
            this.batteryPct = batteryPct;
            this.thermalLevel = thermalLevel;
        }
    }

    private VirexonTelemetry() {}

    public static Float parseDeciCelsius(int deciCelsius) {
        if (deciCelsius <= -200 || deciCelsius >= 1500) {
            return null;
        }
        return deciCelsius / 10f;
    }

    public static ThermalLevel classifyTemp(Float tempC) {
        if (tempC == null) return ThermalLevel.NORMAL;
        if (tempC >= 48.0f) return ThermalLevel.HOT;
        if (tempC >= 46.0f) return ThermalLevel.WARM;
        return ThermalLevel.NORMAL;
    }

    public static Snapshot sample(Context context) {
        ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo memInfo = new ActivityManager.MemoryInfo();
        long ramTotalMb = 0L;
        long ramUsedMb = 0L;
        if (am != null) {
            am.getMemoryInfo(memInfo);
            ramTotalMb = memInfo.totalMem / (1024L * 1024L);
            ramUsedMb = Math.max(0L, memInfo.totalMem - memInfo.availMem) / (1024L * 1024L);
        }

        Float tempC = null;
        Integer batteryPct = null;
        try {
            Intent bat = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bat != null) {
                int rawTemp = bat.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
                if (rawTemp != Integer.MIN_VALUE) {
                    tempC = parseDeciCelsius(rawTemp);
                }
                int level = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (level >= 0 && scale > 0) {
                    batteryPct = Math.max(0, Math.min(100, Math.round((level * 100f) / scale)));
                }
            }
        } catch (Exception e) {
            Log.w("VirexonTelemetry", "Battery telemetry unavailable", e);
        }

        return new Snapshot(ramUsedMb, ramTotalMb, tempC, batteryPct, classifyTemp(tempC));
    }

    public static String formatVmBadge(String accelShort, int width, int height, Snapshot snap) {
        StringBuilder sb = new StringBuilder();
        sb.append(accelShort != null ? accelShort : "QEMU");
        if (width > 0 && height > 0) {
            sb.append(' ').append(width).append('x').append(height);
        }
        if (snap != null && snap.batteryTempC != null) {
            sb.append(String.format(Locale.US, " %.1fC", snap.batteryTempC));
            if (snap.thermalLevel == ThermalLevel.HOT) {
                sb.append(" HOT");
            }
        }
        return sb.toString();
    }
}
