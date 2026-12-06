// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class Sha256VerifierTest {

    private static final String ABC_SHA256 =
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void computesKnownNistVectorFromStream() throws Exception {
        ByteArrayInputStream in = new ByteArrayInputStream("abc".getBytes(StandardCharsets.UTF_8));
        assertEquals(ABC_SHA256, Sha256Verifier.sha256Hex(in));
    }

    @Test
    public void verifiesFileDigestIgnoringCaseAndWhitespace() throws Exception {
        File file = tempFolder.newFile("sample.bin");
        Files.write(file.toPath(), "abc".getBytes(StandardCharsets.UTF_8));

        assertTrue(Sha256Verifier.verify(file, "  " + ABC_SHA256.toUpperCase() + " \n"));
        assertFalse(Sha256Verifier.verify(file, "0000000000000000000000000000000000000000000000000000000000000000"));
        assertFalse(Sha256Verifier.verify(new File(file.getParentFile(), "missing.bin"), ABC_SHA256));
    }
}
