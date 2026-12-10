// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.Locale;

/**
 * Probes real device CPU, memory, Android version, and KGSL/GPU status for UI display.
 */
public final class VirexonHardwareProbe {

    public static final class HardwareSummary {
        public final String deviceModel;
        public final String socLabel;
        public final int cpuCores;
        public final long totalRamBytes;
        public final long availRamBytes;
        public final String androidVersion;
        public final String gpuStatus;

        public HardwareSummary(
                String deviceModel,
                String socLabel,
                int cpuCores,
                long totalRamBytes,
                long availRamBytes,
                String androidVersion,
                String gpuStatus
        ) {
            this.deviceModel = deviceModel;
            this.socLabel = socLabel;
            this.cpuCores = cpuCores;
            this.totalRamBytes = totalRamBytes;
            this.availRamBytes = availRamBytes;
            this.androidVersion = androidVersion;
            this.gpuStatus = gpuStatus;
        }
    }

    private VirexonHardwareProbe() {}

    public static HardwareSummary read(Context context) {
        ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo memInfo = new ActivityManager.MemoryInfo();
        if (am != null) {
            am.getMemoryInfo(memInfo);
        }

        String manufacturer = Build.MANUFACTURER != null ? Build.MANUFACTURER.trim() : "";
        String model = Build.MODEL != null ? Build.MODEL.trim() : "Android";
        String deviceModel = model.toLowerCase(Locale.US).startsWith(manufacturer.toLowerCase(Locale.US))
                ? model
                : (manufacturer + " " + model).trim();

        String soc = "";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && Build.SOC_MODEL != null) {
            soc = Build.SOC_MODEL.trim();
        }
        if (soc.isEmpty() && Build.HARDWARE != null) {
            soc = Build.HARDWARE.trim();
        }

        File kgsl = new File(VirexonDefaults.KGSL_DEVICE_PATH);
        String gpuStatus;
        if (kgsl.exists() && kgsl.canRead() && kgsl.canWrite()) {
            gpuStatus = "Adreno KGSL RW (Turnip ready)";
        } else if (kgsl.exists()) {
            gpuStatus = "Adreno KGSL restricted";
        } else {
            gpuStatus = "Vulkan / Wrapper";
        }

        return new HardwareSummary(
                deviceModel,
                soc,
                Math.max(1, Runtime.getRuntime().availableProcessors()),
                memInfo.totalMem,
                memInfo.availMem,
                "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")",
                gpuStatus
        );
    }

    public static String formatGib(long bytes) {
        if (bytes <= 0L) return "0 GB";
        double gib = bytes / (1024.0 * 1024.0 * 1024.0);
        return String.format(Locale.US, "%.1f GB", gib);
    }

    public static String detectBigCoreHexMask() {
        int total = 0;
        long[] scores = new long[64];
        long maxScore = 0L;
        for (int cpu = 0; cpu < 64; cpu++) {
            File maxFreqFile = new File("/sys/devices/system/cpu/cpu" + cpu + "/cpufreq/cpuinfo_max_freq");
            long val = readFirstLong(maxFreqFile);
            if (val <= 0L) {
                val = readFirstLong(new File("/sys/devices/system/cpu/cpu" + cpu + "/cpu_capacity"));
            }
            if (val <= 0L) {
                File onlineFile = new File("/sys/devices/system/cpu/cpu" + cpu + "/online");
                if (!onlineFile.exists()) {
                    break;
                }
                total++;
                continue;
            }
            scores[cpu] = val;
            if (val > maxScore) {
                maxScore = val;
            }
            total++;
        }
        if (total <= 2 || total > 64 || maxScore <= 0L) {
            return "";
        }
        long mask = 0L;
        int bigCount = 0;
        for (int i = 0; i < total; i++) {
            if (scores[i] > 0L && scores[i] * 10L >= maxScore * 6L) {
                mask |= (1L << i);
                bigCount++;
            }
        }
        if (bigCount < 2 || bigCount >= total || mask == 0L) {
            return "";
        }
        return Long.toHexString(mask);
    }

    private static long readFirstLong(File file) {
        if (file == null || !file.isFile() || !file.canRead()) {
            return 0L;
        }
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line = reader.readLine();
            if (line == null) return 0L;
            return Long.parseLong(line.trim());
        } catch (Exception ignored) {
            return 0L;
        }
    }
}
