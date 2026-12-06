// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.privilege;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class VirexonPrivilegeManagerTest {

    @Test
    public void resolveTierPrefersRootThenShizukuThenNone() {
        assertEquals(VirexonPrivilegeManager.Tier.ROOT, VirexonPrivilegeManager.resolveTier(true, true));
        assertEquals(VirexonPrivilegeManager.Tier.ROOT, VirexonPrivilegeManager.resolveTier(true, false));
        assertEquals(VirexonPrivilegeManager.Tier.SHIZUKU, VirexonPrivilegeManager.resolveTier(false, true));
        assertEquals(VirexonPrivilegeManager.Tier.NONE, VirexonPrivilegeManager.resolveTier(false, false));
    }

    @Test
    public void parsePhantomDisabledRecognizesMonitorFlagAndRaisedLimit() {
        assertTrue(VirexonPrivilegeManager.parsePhantomDisabled("32", "false\n"));
        assertTrue(VirexonPrivilegeManager.parsePhantomDisabled("2147483647", "true"));
        assertFalse(VirexonPrivilegeManager.parsePhantomDisabled("32", "true"));
        assertFalse(VirexonPrivilegeManager.parsePhantomDisabled("null", "null"));
    }

    @Test
    public void sysctlCommandTargetsVmMaxMapCount() {
        assertEquals("sysctl -w vm.max_map_count=262144", VirexonPrivilegeManager.SYSCTL_VM_MAX_MAP_COUNT_CMD);
        assertTrue(VirexonPrivilegeManager.DISABLE_PHANTOM_CMD.contains("settings_enable_monitor_phantom_procs false"));
    }
}
