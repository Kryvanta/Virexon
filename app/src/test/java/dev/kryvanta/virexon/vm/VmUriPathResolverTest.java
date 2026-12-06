// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;

public class VmUriPathResolverTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void resolvesPrimaryHomeAndExternalVolumeDocIds() {
        assertEquals(
                "/storage/emulated/0/Download/Win11_ARM64.iso",
                VmUriPathResolver.resolveExternalStorageDocId(
                        "primary:Download%2FWin11_ARM64.iso", "/storage/emulated/0")
        );
        assertEquals(
                "/storage/emulated/0/Documents/win.iso",
                VmUriPathResolver.resolveExternalStorageDocId(
                        "home:win.iso", "/storage/emulated/0/")
        );
        assertEquals(
                "/storage/1A2B-3C4D/ISOs/win11.iso",
                VmUriPathResolver.resolveExternalStorageDocId(
                        "1A2B-3C4D:ISOs/win11.iso", "/storage/emulated/0")
        );
    }

    @Test
    public void resolvesDownloadsRawPrefixOnly() {
        assertEquals(
                "/storage/emulated/0/Download/win11.iso",
                VmUriPathResolver.resolveDownloadsDocId("raw:%2Fstorage%2Femulated%2F0%2FDownload%2Fwin11.iso")
        );
        assertNull(VmUriPathResolver.resolveDownloadsDocId("msf:1000001234"));
    }

    @Test
    public void resolvesByDisplayNameAcrossCandidateDirsMatchingSize() throws Exception {
        File dir1 = tempFolder.newFolder("download");
        File dir2 = tempFolder.newFolder("docs");
        File wrong = new File(dir1, "win11.iso");
        File right = new File(dir2, "win11.iso");
        Files.write(wrong.toPath(), new byte[]{1, 2});
        Files.write(right.toPath(), new byte[]{1, 2, 3, 4, 5});

        String found = VmUriPathResolver.resolveByDisplayName("win11.iso", 5L, new File[]{dir1, dir2});
        assertEquals(right.getAbsolutePath(), found);
    }
}
