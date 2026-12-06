// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon;

import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;

public class VirexonPerfProfileTest {

    @Test
    public void parsesKeysWithBalancedFallback() {
        assertEquals(VirexonPerfProfile.POWER_SAVER, VirexonPerfProfile.fromKey("power_saver"));
        assertEquals(VirexonPerfProfile.GAMING, VirexonPerfProfile.fromKey("GAMING"));
        assertEquals(VirexonPerfProfile.BALANCED, VirexonPerfProfile.fromKey("unknown"));
        assertEquals(VirexonPerfProfile.BALANCED, VirexonPerfProfile.fromKey(null));
    }

    @Test
    public void appliesExpectedEnvVarsPerProfile() {
        Map<String, String> power = new LinkedHashMap<>();
        VirexonPerfProfile.applyToEnvVars("power_saver", power);
        assertEquals("30", power.get("DXVK_FRAME_RATE"));
        assertEquals("2", power.get("BOX64_DYNAREC_SAFEFLAGS"));

        Map<String, String> balanced = new LinkedHashMap<>();
        VirexonPerfProfile.applyToEnvVars("balanced", balanced);
        assertEquals("60", balanced.get("DXVK_FRAME_RATE"));
        assertEquals("1", balanced.get("BOX64_DYNAREC_SAFEFLAGS"));

        Map<String, String> gaming = new LinkedHashMap<>();
        VirexonPerfProfile.applyToEnvVars("gaming", gaming);
        assertEquals("0", gaming.get("DXVK_FRAME_RATE"));
        assertEquals("1", gaming.get("BOX64_DYNAREC_FASTNAN"));
        assertEquals("1", gaming.get("BOX64_DYNAREC_FASTROUND"));
    }
}
