// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class VirexonVirtualizationProbeTest {

    @Test
    public void autoPrefersNativeKvmWhenDirectlyRw() {
        VirexonVirtualizationProbe.ProbeResult probe = new VirexonVirtualizationProbe.ProbeResult(
                true, "uid=0(root)", true, true, true, false, "6.1.0", 8,
                VirexonVirtualizationProbe.AccelMode.KVM_NATIVE
        );
        assertEquals(
                VirexonVirtualizationProbe.AccelMode.KVM_NATIVE,
                VirexonVirtualizationProbe.resolveMode(probe, VirexonVirtualizationProbe.AccelPreference.AUTO)
        );
    }

    @Test
    public void autoSelectsKvmRootWhenKvmNeedsRoot() {
        VirexonVirtualizationProbe.ProbeResult probe = new VirexonVirtualizationProbe.ProbeResult(
                true, "uid=0(root)", true, false, true, false, "5.15.216", 8,
                VirexonVirtualizationProbe.AccelMode.KVM_ROOT
        );
        assertEquals(
                VirexonVirtualizationProbe.AccelMode.KVM_ROOT,
                VirexonVirtualizationProbe.resolveMode(probe, VirexonVirtualizationProbe.AccelPreference.AUTO)
        );
    }

    @Test
    public void autoSelectsTcgRootBoostWhenRootedWithoutKvm() {
        VirexonVirtualizationProbe.ProbeResult probe = new VirexonVirtualizationProbe.ProbeResult(
                true, "uid=0(root)", false, false, false, true, "5.15.216-onigiri", 8,
                VirexonVirtualizationProbe.AccelMode.TCG_ROOT_BOOST
        );
        assertEquals(
                VirexonVirtualizationProbe.AccelMode.TCG_ROOT_BOOST,
                VirexonVirtualizationProbe.resolveMode(probe, VirexonVirtualizationProbe.AccelPreference.AUTO)
        );
        assertEquals(
                VirexonVirtualizationProbe.AccelMode.TCG_ROOT_BOOST,
                VirexonVirtualizationProbe.resolveMode(probe, VirexonVirtualizationProbe.AccelPreference.KVM_ROOT)
        );
    }

    @Test
    public void fallsBackToTcgNonRootWhenUnrootedOrForced() {
        VirexonVirtualizationProbe.ProbeResult unrooted = new VirexonVirtualizationProbe.ProbeResult(
                false, "", false, false, false, false, "5.15.216", 8,
                VirexonVirtualizationProbe.AccelMode.TCG_NON_ROOT
        );
        assertEquals(
                VirexonVirtualizationProbe.AccelMode.TCG_NON_ROOT,
                VirexonVirtualizationProbe.resolveMode(unrooted, VirexonVirtualizationProbe.AccelPreference.AUTO)
        );

        VirexonVirtualizationProbe.ProbeResult rooted = new VirexonVirtualizationProbe.ProbeResult(
                true, "uid=0(root)", true, true, true, true, "6.1.0", 8,
                VirexonVirtualizationProbe.AccelMode.KVM_NATIVE
        );
        assertEquals(
                VirexonVirtualizationProbe.AccelMode.TCG_NON_ROOT,
                VirexonVirtualizationProbe.resolveMode(rooted, VirexonVirtualizationProbe.AccelPreference.TCG_NON_ROOT)
        );
    }
}
