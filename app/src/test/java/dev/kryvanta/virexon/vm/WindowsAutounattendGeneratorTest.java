// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public class WindowsAutounattendGeneratorTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void xmlContainsArm64AndAllLabConfigBypasses() {
        String xml = WindowsAutounattendGenerator.buildAutounattendXml();
        assertTrue(xml.contains("processorArchitecture=\"arm64\""));
        assertTrue(xml.contains("BypassTPMCheck"));
        assertTrue(xml.contains("BypassSecureBootCheck"));
        assertTrue(xml.contains("BypassRAMCheck"));
        assertTrue(xml.contains("BypassCPUCheck"));
        assertTrue(xml.contains("BypassStorageCheck"));
        assertTrue(xml.contains("BypassDiskCheck"));
        assertTrue(xml.contains("AllowUpgradesWithUnsupportedTPMOrCPU"));
        assertTrue(xml.contains("BypassNRO"));
    }

    @Test
    public void isoBytesHaveValidDescriptorsAndWriteToDisk() throws Exception {
        String xml = WindowsAutounattendGenerator.buildAutounattendXml();
        byte[] iso = WindowsAutounattendGenerator.buildIsoBytes(xml);
        assertEquals(0, iso.length % 2048);
        assertTrue(iso.length >= 26 * 2048);

        // Sector 16: Primary Volume Descriptor
        int pvdOff = 16 * 2048;
        assertEquals(1, iso[pvdOff]);
        assertEquals("CD001", new String(iso, pvdOff + 1, 5, StandardCharsets.US_ASCII));

        // Sector 17: Supplementary Volume Descriptor (Joliet)
        int svdOff = 17 * 2048;
        assertEquals(2, iso[svdOff]);
        assertEquals("CD001", new String(iso, svdOff + 1, 5, StandardCharsets.US_ASCII));
        assertEquals(0x25, iso[svdOff + 88]);
        assertEquals(0x2F, iso[svdOff + 89]);
        assertEquals(0x45, iso[svdOff + 90]);

        // Sector 18: Terminator
        assertEquals((byte) 0xFF, iso[18 * 2048]);

        // Sector 25: UTF-8 XML payload
        byte[] xmlBytes = xml.getBytes(StandardCharsets.UTF_8);
        String extractedPayload = new String(iso, 25 * 2048, xmlBytes.length, StandardCharsets.UTF_8);
        assertEquals(xml, extractedPayload);

        File out = new File(tempFolder.getRoot(), "autounattend.iso");
        WindowsAutounattendGenerator.writeAutounattendIso(out);
        assertTrue(out.isFile());
        assertEquals(iso.length, Files.size(out.toPath()));
    }
}
