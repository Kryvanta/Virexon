// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/**
 * Computes and verifies SHA-256 digests for downloaded runtime components.
 */
public final class Sha256Verifier {

    private static final int BUFFER_SIZE = 32 * 1024;

    private Sha256Verifier() {}

    public static String sha256Hex(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            return sha256Hex(in);
        }
    }

    public static String sha256Hex(InputStream in) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
        byte[] buffer = new byte[BUFFER_SIZE];
        int read;
        while ((read = in.read(buffer)) != -1) {
            if (read > 0) {
                digest.update(buffer, 0, read);
            }
        }
        byte[] hash = digest.digest();
        StringBuilder sb = new StringBuilder(hash.length * 2);
        for (byte b : hash) {
            sb.append(String.format(Locale.US, "%02x", b & 0xff));
        }
        return sb.toString();
    }

    public static boolean verify(File file, String expectedHex) throws IOException {
        if (file == null || !file.isFile() || expectedHex == null || expectedHex.trim().isEmpty()) {
            return false;
        }
        String normalized = expectedHex.trim().toLowerCase(Locale.US);
        return sha256Hex(file).equals(normalized);
    }
}
