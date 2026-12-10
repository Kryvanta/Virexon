// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon;

import java.io.File;

/**
 * Runtime defaults and applicationId-aware paths for Virexon containers.
 */
public final class VirexonDefaults {

    public static final String KGSL_DEVICE_PATH = "/dev/kgsl-3d0";
    public static final String DEFAULT_WINE_VERSION = "proton-9.0-arm64ec";
    public static final String DEFAULT_TURNIP_VERSION = "turnip25.1.0";
    public static final String DEFAULT_DXVK_VERSION = "2.3.1-arm64ec-gplasync";
    public static final String DEFAULT_VKD3D_VERSION = "2.12-0";
    public static final String LEGACY_PACKAGE_ID = "com.winlator.cmod";

    private VirexonDefaults() {}

    public static boolean hasAdrenoKgsl() {
        return hasAdrenoKgsl(new File(KGSL_DEVICE_PATH));
    }

    public static boolean hasAdrenoKgsl(File kgslDevice) {
        return kgslDevice != null && kgslDevice.exists();
    }

    public static String defaultGraphicsDriverConfig() {
        return defaultGraphicsDriverConfig(hasAdrenoKgsl());
    }

    public static String defaultGraphicsDriverConfig(boolean adrenoKgslAvailable) {
        String driverVersion = adrenoKgslAvailable ? DEFAULT_TURNIP_VERSION : "System";
        return "version=" + driverVersion
                + ";blacklistedExtensions="
                + ";maxDeviceMemory=0"
                + ";adrenotoolsTurnip=1"
                + ";frameSync=Normal";
    }

    public static String defaultDxWrapperConfig() {
        return "version=" + DEFAULT_DXVK_VERSION
                + ",framerate=0,maxDeviceMemory=0,async=1,asyncCache=1"
                + ",vkd3dVersion=" + DEFAULT_VKD3D_VERSION
                + ",vkd3dLevel=12_1";
    }

    public static String defaultDrives(String downloadsPath, String appId) {
        String safeDownloads = (downloadsPath == null || downloadsPath.isEmpty())
                ? "/sdcard/Download"
                : downloadsPath;
        return "D:" + safeDownloads + "E:/data/data/" + appId + "/storage";
    }

    public static String storageDirSuffix(String appId) {
        return "/" + appId + "/storage";
    }

    public static String[] mediaConvEnvVars(String filesDirPath) {
        String homeXuser = filesDirPath + "/imagefs/home/xuser";
        return new String[] {
                "MEDIACONV_AUDIO_DUMP_FILE=" + homeXuser + "/audio.dmp",
                "MEDIACONV_VIDEO_DUMP_FILE=" + homeXuser + "/video.dmp",
                "MEDIACONV_VIDEO_TRANSCODED_FILE=" + homeXuser + "/transcoded.mkv",
                "MEDIACONV_AUDIO_TRANSCODED_FILE=" + homeXuser + "/transcoded.wav",
                "MEDIACONV_BLANK_AUDIO_FILE=" + homeXuser + "/blank.wav",
                "MEDIACONV_BLANK_VIDEO_FILE=" + homeXuser + "/blank.mkv",
        };
    }

    public static String rewriteLegacyPackagePaths(String content, String filesDirPath) {
        if (content == null || content.isEmpty() || filesDirPath == null || filesDirPath.isEmpty()) {
            return content;
        }
        return content
                .replace("/data/data/" + LEGACY_PACKAGE_ID + "/files", filesDirPath)
                .replace("/data/user/0/" + LEGACY_PACKAGE_ID + "/files", filesDirPath);
    }
}
