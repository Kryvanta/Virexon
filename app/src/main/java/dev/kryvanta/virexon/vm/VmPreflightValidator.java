// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Validates VM configuration against host hardware, architecture, and storage limits before creation or boot.
 */
public final class VmPreflightValidator {

    private VmPreflightValidator() {}

    public static List<String> validate(
            String isoPath,
            int ramMb,
            long hostTotalRamBytes,
            long freeStorageBytes
    ) {
        List<String> warnings = new ArrayList<>();

        if (isoPath != null && !isoPath.trim().isEmpty()) {
            String trimmed = isoPath.trim();
            File isoFile = new File(trimmed);
            if (!isoFile.isFile() || isoFile.length() == 0L) {
                warnings.add("ISO file does not exist or is empty: " + trimmed);
            }
            String lower = isoFile.getName().toLowerCase(Locale.US);
            boolean looksX86 = lower.contains("x64") || lower.contains("amd64")
                    || lower.contains("x86_64") || lower.contains("win32") || lower.contains("_x86");
            boolean looksArm64 = lower.contains("arm64") || lower.contains("aarch64");
            if (looksX86 && !looksArm64) {
                warnings.add("Selected ISO appears to be x86/x64 (" + isoFile.getName()
                        + "). QEMU AArch64 requires a Windows 10/11 ARM64 image.");
            }
        }

        if (hostTotalRamBytes > 0L) {
            long totalMb = hostTotalRamBytes / (1024L * 1024L);
            if (totalMb > 0L && ramMb > (totalMb * 60L) / 100L) {
                warnings.add("Requested VM RAM (" + ramMb + " MB) exceeds 60% of host RAM ("
                        + totalMb + " MB) and may trigger Android low-memory kills.");
            }
        }

        if (freeStorageBytes >= 0L && freeStorageBytes < 256L * 1024L * 1024L) {
            long freeMb = freeStorageBytes / (1024L * 1024L);
            warnings.add("Low free internal storage (" + freeMb + " MB free, recommended >= 256 MB).");
        } else if (isoPath != null && !isoPath.trim().isEmpty()
                && freeStorageBytes >= 256L * 1024L * 1024L
                && freeStorageBytes < 15L * 1024L * 1024L * 1024L) {
            String freeGb = String.format(Locale.US, "%.1f GB", freeStorageBytes / (1024.0 * 1024.0 * 1024.0));
            warnings.add("Low free internal storage for Windows installation (" + freeGb
                    + " free). Recommended >= 15 GB free so disk.qcow2 does not hit ENOSPC around 20%.");
        }

        return warnings;
    }
}
