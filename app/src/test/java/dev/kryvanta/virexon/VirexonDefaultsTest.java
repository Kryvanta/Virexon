// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class VirexonDefaultsTest {

    @Test
    public void graphicsDriverConfigSelectsTurnipWhenKgslAvailable() {
        String config = VirexonDefaults.defaultGraphicsDriverConfig(true);
        assertTrue(config.contains("version=" + VirexonDefaults.DEFAULT_TURNIP_VERSION));
        assertTrue(config.contains("adrenotoolsTurnip=1"));
    }

    @Test
    public void graphicsDriverConfigFallsBackToSystemWithoutKgsl() {
        String config = VirexonDefaults.defaultGraphicsDriverConfig(false);
        assertTrue(config.contains("version=System"));
    }

    @Test
    public void dxWrapperConfigUsesArm64EcGplasyncDxvk() {
        String config = VirexonDefaults.defaultDxWrapperConfig();
        assertTrue(config.contains("version=" + VirexonDefaults.DEFAULT_DXVK_VERSION));
        assertTrue(config.contains("vkd3dVersion=" + VirexonDefaults.DEFAULT_VKD3D_VERSION));
    }

    @Test
    public void defaultDrivesUseProvidedApplicationId() {
        String drives = VirexonDefaults.defaultDrives("/sdcard/Download", "dev.kryvanta.virexon");
        assertEquals("D:/sdcard/DownloadE:/data/data/dev.kryvanta.virexon/storage", drives);
    }

    @Test
    public void rewriteLegacyPackagePathsReplacesBothDataForms() {
        String input = "\"library_path\": \"/data/data/com.winlator.cmod/files/imagefs/usr/lib/libvulkan_wrapper.so\"\n"
                + "<include>/data/user/0/com.winlator.cmod/files/imagefs/usr/etc/dbus-1/session.conf</include>";
        String actual = VirexonDefaults.rewriteLegacyPackagePaths(input, "/data/data/dev.kryvanta.virexon/files");

        assertFalse(actual.contains("com.winlator.cmod"));
        assertTrue(actual.contains("/data/data/dev.kryvanta.virexon/files/imagefs/usr/lib/libvulkan_wrapper.so"));
        assertTrue(actual.contains("/data/data/dev.kryvanta.virexon/files/imagefs/usr/etc/dbus-1/session.conf"));
        assertNull(VirexonDefaults.rewriteLegacyPackagePaths(null, "/data/data/dev.kryvanta.virexon/files"));
    }
}
