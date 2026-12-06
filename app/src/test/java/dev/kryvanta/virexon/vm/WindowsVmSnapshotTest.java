// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class WindowsVmSnapshotTest {

    @Test
    public void parsesQemuImgSnapshotTableOutput() {
        String sample = "Snapshot list:\n"
                + "ID        TAG               VM SIZE                DATE       VM CLOCK     ICOUNT\n"
                + "1         clean_boot             0 B 2026-12-06 18:10:05 00:01:23.456\n"
                + "2         pre_dx11         12.4 MiB 2026-12-06 19:02:11 00:05:44.000\n";

        List<WindowsVmManager.VmSnapshot> list = WindowsVmManager.parseSnapshotList(sample);
        assertEquals(2, list.size());
        assertEquals("1", list.get(0).id);
        assertEquals("clean_boot", list.get(0).tag);
        assertEquals("0 B", list.get(0).vmSize);
        assertEquals("2026-12-06 18:10:05", list.get(0).date);
        assertEquals("00:01:23.456", list.get(0).vmClock);
        assertEquals("2", list.get(1).id);
        assertEquals("pre_dx11", list.get(1).tag);
        assertEquals("12.4 MiB", list.get(1).vmSize);
        assertTrue(list.get(1).date.startsWith("2026-12-06"));
    }

    @Test
    public void sanitizesSnapshotNamesSafely() {
        assertEquals("clean_install_1", WindowsVmManager.sanitizeSnapshotName(" clean install.1 "));
        assertEquals("snaprmtest", WindowsVmManager.sanitizeSnapshotName("snap;rm/test"));
        assertEquals("", WindowsVmManager.sanitizeSnapshotName("   /// "));
    }
}
