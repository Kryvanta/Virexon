// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon;

import android.content.Context;

import com.winlator.cmod.box86_64.Box86_64Preset;

import java.util.Locale;

/**
 * Builds device-tuned container presets based on probed SoC cores, RAM, and Adreno KGSL support.
 */
public final class VirexonAutoPreset {

    public enum Mode {
        RECOMMENDED,
        GAMING,
        COMPATIBILITY
    }

    public static final class Spec {
        public final String screenSize;
        public final String graphicsDriver;
        public final String graphicsDriverConfig;
        public final String dxWrapper;
        public final String dxWrapperConfig;
        public final String box64Preset;
        public final String fexTsoPreset;
        public final String fexX87Preset;
        public final String fexMultiblock;
        public final String cpuList;
        public final boolean showFps;
        public final String hardwareLabel;

        public Spec(
                String screenSize,
                String graphicsDriver,
                String graphicsDriverConfig,
                String dxWrapper,
                String dxWrapperConfig,
                String box64Preset,
                String fexTsoPreset,
                String fexX87Preset,
                String fexMultiblock,
                String cpuList,
                boolean showFps,
                String hardwareLabel
        ) {
            this.screenSize = screenSize;
            this.graphicsDriver = graphicsDriver;
            this.graphicsDriverConfig = graphicsDriverConfig;
            this.dxWrapper = dxWrapper;
            this.dxWrapperConfig = dxWrapperConfig;
            this.box64Preset = box64Preset;
            this.fexTsoPreset = fexTsoPreset;
            this.fexX87Preset = fexX87Preset;
            this.fexMultiblock = fexMultiblock;
            this.cpuList = cpuList;
            this.showFps = showFps;
            this.hardwareLabel = hardwareLabel;
        }
    }

    private static final long LOW_RAM_THRESHOLD_BYTES = (long) (4.5 * 1024.0 * 1024.0 * 1024.0);

    private VirexonAutoPreset() {}

    public static Spec build(Context context, Mode mode) {
        VirexonHardwareProbe.HardwareSummary hw = VirexonHardwareProbe.read(context);
        boolean hasKgsl = VirexonDefaults.hasAdrenoKgsl();
        String hwLabel = String.format(
                Locale.US,
                "%s | %d cores | %s RAM | %s",
                hw.socLabel.isEmpty() ? hw.deviceModel : hw.socLabel,
                hw.cpuCores,
                VirexonHardwareProbe.formatGib(hw.totalRamBytes),
                hw.gpuStatus
        );
        return build(mode, hasKgsl, hw.cpuCores, hw.totalRamBytes, hwLabel);
    }

    public static Spec build(Mode mode, boolean hasAdrenoKgsl, int cpuCores, long totalRamBytes) {
        String label = String.format(
                Locale.US,
                "%d cores | %s RAM | %s",
                cpuCores,
                VirexonHardwareProbe.formatGib(totalRamBytes),
                hasAdrenoKgsl ? "Adreno KGSL" : "System GPU"
        );
        return build(mode, hasAdrenoKgsl, cpuCores, totalRamBytes, label);
    }

    private static Spec build(Mode mode, boolean hasAdrenoKgsl, int cpuCores, long totalRamBytes, String hardwareLabel) {
        int safeCores = Math.max(1, cpuCores);
        boolean lowRam = totalRamBytes > 0L && totalRamBytes <= LOW_RAM_THRESHOLD_BYTES;

        String driverVersion = hasAdrenoKgsl ? VirexonDefaults.DEFAULT_TURNIP_VERSION : "System";
        String frameSync = (mode == Mode.GAMING) ? "Never" : "Normal";
        String graphicsDriverConfig = "version=" + driverVersion
                + ";blacklistedExtensions="
                + ";maxDeviceMemory=0"
                + ";adrenotoolsTurnip=1"
                + ";frameSync=" + frameSync;

        int fpsCap;
        int async;
        int asyncCache;
        String box64Preset;
        String fexTso;
        String fexX87;
        String fexMultiblock;
        String screenSize;
        boolean showFps;

        switch (mode) {
            case GAMING:
                fpsCap = 0;
                async = 1;
                asyncCache = 1;
                box64Preset = Box86_64Preset.PERFORMANCE;
                fexTso = "Fastest";
                fexX87 = "Fast";
                fexMultiblock = "Enabled";
                screenSize = lowRam ? "960x544" : "1280x720";
                showFps = true;
                break;
            case COMPATIBILITY:
                fpsCap = 60;
                async = 0;
                asyncCache = 0;
                box64Preset = Box86_64Preset.STABILITY;
                fexTso = "Slow";
                fexX87 = "Slow";
                fexMultiblock = "Disabled";
                screenSize = "1280x720";
                showFps = false;
                break;
            case RECOMMENDED:
            default:
                fpsCap = 60;
                async = 1;
                asyncCache = 1;
                box64Preset = Box86_64Preset.INTERMEDIATE;
                fexTso = "Fast";
                fexX87 = "Fast";
                fexMultiblock = "Enabled";
                screenSize = lowRam ? "960x544" : "1280x720";
                showFps = false;
                break;
        }

        String dxWrapperConfig = "version=" + VirexonDefaults.DEFAULT_DXVK_VERSION
                + ",framerate=" + fpsCap
                + ",maxDeviceMemory=0"
                + ",async=" + async
                + ",asyncCache=" + asyncCache
                + ",vkd3dVersion=" + VirexonDefaults.DEFAULT_VKD3D_VERSION
                + ",vkd3dLevel=12_1";

        int startCore = (mode != Mode.COMPATIBILITY && safeCores >= 8) ? 2 : 0;
        StringBuilder cpuBuilder = new StringBuilder();
        for (int i = startCore; i < safeCores; i++) {
            if (cpuBuilder.length() > 0) cpuBuilder.append(',');
            cpuBuilder.append(i);
        }

        return new Spec(
                screenSize,
                "wrapper",
                graphicsDriverConfig,
                "dxvk",
                dxWrapperConfig,
                box64Preset,
                fexTso,
                fexX87,
                fexMultiblock,
                cpuBuilder.toString(),
                showFps,
                hardwareLabel
        );
    }
}
