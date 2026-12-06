// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ShaderCacheManagerTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void measuresAndClearsShaderCachesWhilePreservingGameSaves() throws Exception {
        File home = tempFolder.newFolder("home");
        File mesaDir = new File(home, ".cache/mesa_shader_cache/aa");
        mesaDir.mkdirs();
        File cacheBlob = new File(mesaDir, "blob.bin");
        try (FileOutputStream fos = new FileOutputStream(cacheBlob)) {
            fos.write(new byte[2048]);
        }

        File dxvkCache = new File(home, "game.dxvk-cache");
        try (FileOutputStream fos = new FileOutputStream(dxvkCache)) {
            fos.write(new byte[1024]);
        }

        File saveFile = new File(home, "Documents/savegame.sav");
        saveFile.getParentFile().mkdirs();
        try (FileOutputStream fos = new FileOutputStream(saveFile)) {
            fos.write(new byte[512]);
        }

        long measured = ShaderCacheManager.measureCacheBytes(Collections.singletonList(home));
        assertEquals(3072L, measured);

        ShaderCacheManager.ClearResult res = ShaderCacheManager.clearShaderCaches(Arrays.asList(home));
        assertEquals(2, res.filesDeleted);
        assertEquals(3072L, res.bytesFreed);
        assertFalse(cacheBlob.exists());
        assertFalse(dxvkCache.exists());
        assertTrue(saveFile.exists());
        assertEquals(0L, ShaderCacheManager.measureCacheBytes(Collections.singletonList(home)));
    }
}
