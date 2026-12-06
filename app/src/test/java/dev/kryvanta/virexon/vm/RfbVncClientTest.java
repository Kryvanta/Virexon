// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class RfbVncClientTest {

    @Test
    public void decodesLittleEndianBgrxToArgb8888() {
        // Two 32-bit LE pixels: (R=0x11, G=0x22, B=0x33) and (R=0xAA, G=0xBB, B=0xCC)
        byte[] raw = new byte[]{
                0x33, 0x22, 0x11, 0x00,
                (byte) 0xCC, (byte) 0xBB, (byte) 0xAA, 0x00
        };
        int[] fb = new int[4];
        RfbVncClient.decodeRawBgrxRect(raw, 0, 1, 2, 1, fb, 2, 2);
        assertEquals(0xFF112233, fb[2]);
        assertEquals(0xFFAABBCC, fb[3]);
    }

    @Test
    public void copiesOverlappingRectWithoutCorruption() {
        int[] fb = new int[]{
                1, 2, 3, 4,
                5, 6, 7, 8,
                9, 10, 11, 12,
                13, 14, 15, 16
        };
        // Shift 2x2 block at (0,0) -> (1,1) overlapping at (1,1)=6
        RfbVncClient.copyRect(0, 0, 1, 1, 2, 2, fb, 4, 4);
        assertEquals(1, fb[1 * 4 + 1]);
        assertEquals(2, fb[1 * 4 + 2]);
        assertEquals(5, fb[2 * 4 + 1]);
        assertEquals(6, fb[2 * 4 + 2]);
    }
}
