// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.display;

import android.view.Display;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ExternalDisplayHelperTest {

    @Test
    public void detectsExternalAndWifiDisplaysAndIgnoresVirtualDex() {
        assertTrue(ExternalDisplayHelper.isExternalDisplayType(ExternalDisplayHelper.TYPE_EXTERNAL, 0, "HDMI"));
        assertTrue(ExternalDisplayHelper.isExternalDisplayType(ExternalDisplayHelper.TYPE_WIFI, 0, "Miracast"));
        assertFalse(ExternalDisplayHelper.isExternalDisplayType(1, Display.FLAG_PRESENTATION, "Built-in"));
        assertFalse(ExternalDisplayHelper.isExternalDisplayType(5, Display.FLAG_PRESENTATION, "Desktop"));
        assertTrue(ExternalDisplayHelper.isExternalDisplayType(null, Display.FLAG_PRESENTATION, "USB-C DP"));
        assertFalse(ExternalDisplayHelper.isExternalDisplayType(null, Display.FLAG_PRESENTATION, "Desktop"));
        assertFalse(ExternalDisplayHelper.isExternalDisplayType(null, 0, "Unknown"));
    }
}
