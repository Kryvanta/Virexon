// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Generates a valid ISO 9660 + Joliet image (`autounattend.iso`) containing a Windows 11 ARM64
 * `autounattend.xml` that bypasses TPM 2.0, Secure Boot, RAM, CPU, Storage, and Microsoft Account (OOBE NRO).
 */
public final class WindowsAutounattendGenerator {

    private static final int SECTOR_SIZE = 2048;
    private static final String VOLUME_ID = "VIREXON_UNATTEND";
    private static final String FILE_ID_ISO9660 = "AUTOUNATTEND.XML;1";
    private static final String FILE_ID_JOLIET = "autounattend.xml;1";

    private WindowsAutounattendGenerator() {}

    public static String buildAutounattendXml() {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
                .append("<unattend xmlns=\"urn:schemas-microsoft-com:unattend\" ")
                .append("xmlns:wcm=\"http://schemas.microsoft.com/WMIConfig/2002/State\" ")
                .append("xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\">\n")
                .append("  <settings pass=\"windowsPE\">\n")
                .append("    <component name=\"Microsoft-Windows-Setup\" processorArchitecture=\"arm64\" ")
                .append("publicKeyToken=\"31bf3856ad364e35\" language=\"neutral\" versionScope=\"nonSxS\">\n")
                .append("      <RunSynchronous>\n");
        appendRunSyncReg(sb, 1, "Bypass TPM 2.0 check", "HKLM\\SYSTEM\\Setup\\LabConfig", "BypassTPMCheck");
        appendRunSyncReg(sb, 2, "Bypass Secure Boot check", "HKLM\\SYSTEM\\Setup\\LabConfig", "BypassSecureBootCheck");
        appendRunSyncReg(sb, 3, "Bypass RAM check", "HKLM\\SYSTEM\\Setup\\LabConfig", "BypassRAMCheck");
        appendRunSyncReg(sb, 4, "Bypass CPU check", "HKLM\\SYSTEM\\Setup\\LabConfig", "BypassCPUCheck");
        appendRunSyncReg(sb, 5, "Bypass storage check", "HKLM\\SYSTEM\\Setup\\LabConfig", "BypassStorageCheck");
        appendRunSyncReg(sb, 6, "Bypass disk check", "HKLM\\SYSTEM\\Setup\\LabConfig", "BypassDiskCheck");
        appendRunSyncReg(sb, 7, "Allow upgrade without TPM or CPU check", "HKLM\\SYSTEM\\Setup\\MoSetup", "AllowUpgradesWithUnsupportedTPMOrCPU");
        sb.append("      </RunSynchronous>\n")
                .append("    </component>\n")
                .append("  </settings>\n")
                .append("  <settings pass=\"specialize\">\n")
                .append("    <component name=\"Microsoft-Windows-Deployment\" processorArchitecture=\"arm64\" ")
                .append("publicKeyToken=\"31bf3856ad364e35\" language=\"neutral\" versionScope=\"nonSxS\">\n")
                .append("      <RunSynchronous>\n");
        appendRunSyncReg(sb, 1, "Bypass Microsoft account requirement during OOBE", "HKLM\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\OOBE", "BypassNRO");
        appendRunSyncRegValue(sb, 2, "Disable Acrylic blur on logon screen", "HKLM\\SOFTWARE\\Policies\\Microsoft\\Windows\\System", "DisableAcrylicBackgroundOnLogon", 1);
        appendRunSyncRegValue(sb, 3, "Disable taskbar widgets feed", "HKLM\\SOFTWARE\\Policies\\Microsoft\\Dsh", "AllowNewsAndInterests", 0);
        appendRunSyncRegValue(sb, 4, "Disable SysMain background prefetch service", "HKLM\\SYSTEM\\CurrentControlSet\\Services\\SysMain", "Start", 4);
        appendRunSyncRegValue(sb, 5, "Disable shell transparency effects for default profile", "HKU\\.DEFAULT\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize", "EnableTransparency", 0);
        appendRunSyncRegValue(sb, 6, "Disable Windows Search indexing service", "HKLM\\SYSTEM\\CurrentControlSet\\Services\\WSearch", "Start", 4);
        appendRunSyncRegValue(sb, 7, "Disable Diagnostics Tracking service", "HKLM\\SYSTEM\\CurrentControlSet\\Services\\DiagTrack", "Start", 4);
        appendRunSyncRegValue(sb, 8, "Disable Delivery Optimization P2P service", "HKLM\\SYSTEM\\CurrentControlSet\\Services\\DoSvc", "Start", 4);
        appendRunSyncRegValue(sb, 9, "Disable Hibernation", "HKLM\\SYSTEM\\CurrentControlSet\\Control\\Power", "HibernateEnabled", 0);
        appendRunSyncRegValue(sb, 10, "Disable DWM window animations", "HKLM\\SOFTWARE\\Policies\\Microsoft\\Windows\\DWM", "DisallowAnimations", 1);
        appendRunSyncRegValue(sb, 11, "Disable consumer feature auto-installs", "HKLM\\SOFTWARE\\Policies\\Microsoft\\Windows\\CloudContent", "DisableWindowsConsumerFeatures", 1);
        appendRunSyncRegValue(sb, 12, "Disable Game DVR background capture", "HKLM\\SOFTWARE\\Policies\\Microsoft\\Windows\\GameDVR", "AllowGameDVR", 0);
        sb.append("      </RunSynchronous>\n")
                .append("    </component>\n")
                .append("  </settings>\n")
                .append("</unattend>\n");
        return sb.toString();
    }

    private static void appendRunSyncReg(
            StringBuilder sb,
            int order,
            String description,
            String regKey,
            String valueName
    ) {
        appendRunSyncRegValue(sb, order, description, regKey, valueName, 1);
    }

    private static void appendRunSyncRegValue(
            StringBuilder sb,
            int order,
            String description,
            String regKey,
            String valueName,
            int dwordValue
    ) {
        sb.append("        <RunSynchronousCommand wcm:action=\"add\">\n")
                .append("          <Order>").append(order).append("</Order>\n")
                .append("          <Description>").append(description).append("</Description>\n")
                .append("          <Path>reg.exe add \"").append(regKey).append("\" /v ")
                .append(valueName).append(" /t REG_DWORD /d ").append(dwordValue).append(" /f</Path>\n")
                .append("        </RunSynchronousCommand>\n");
    }

    public static void writeAutounattendIso(File targetFile) throws IOException {
        File parent = targetFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Cannot create parent directory: " + parent);
        }
        byte[] iso = buildIsoBytes(buildAutounattendXml());
        try (FileOutputStream out = new FileOutputStream(targetFile, false)) {
            out.write(iso);
        }
    }

    public static byte[] buildIsoBytes(String xmlContent) {
        byte[] fileData = xmlContent.getBytes(StandardCharsets.UTF_8);
        int fileSectors = Math.max(1, (fileData.length + SECTOR_SIZE - 1) / SECTOR_SIZE);

        final int pvdLba = 16;
        final int svdLba = 17;
        final int termLba = 18;
        final int pvdRootLba = 19;
        final int svdRootLba = 20;
        final int pvdPathLLba = 21;
        final int pvdPathMLba = 22;
        final int svdPathLLba = 23;
        final int svdPathMLba = 24;
        final int fileDataLba = 25;
        int totalSectors = fileDataLba + fileSectors;

        byte[] pvdRoot = buildDirectorySector(
                pvdRootLba,
                fileDataLba,
                fileData.length,
                FILE_ID_ISO9660.getBytes(StandardCharsets.US_ASCII)
        );
        byte[] svdRoot = buildDirectorySector(
                svdRootLba,
                fileDataLba,
                fileData.length,
                FILE_ID_JOLIET.getBytes(StandardCharsets.UTF_16BE)
        );

        byte[] pvdPathL = buildRootPathTable(pvdRootLba, false, false);
        byte[] pvdPathM = buildRootPathTable(pvdRootLba, true, false);
        byte[] svdPathL = buildRootPathTable(svdRootLba, false, true);
        byte[] svdPathM = buildRootPathTable(svdRootLba, true, true);

        byte[] image = new byte[totalSectors * SECTOR_SIZE];

        writeVolumeDescriptor(image, pvdLba, false, totalSectors, pvdRootLba, pvdPathLLba, pvdPathMLba);
        writeVolumeDescriptor(image, svdLba, true, totalSectors, svdRootLba, svdPathLLba, svdPathMLba);
        writeTerminatorDescriptor(image, termLba);

        System.arraycopy(pvdRoot, 0, image, pvdRootLba * SECTOR_SIZE, SECTOR_SIZE);
        System.arraycopy(svdRoot, 0, image, svdRootLba * SECTOR_SIZE, SECTOR_SIZE);
        System.arraycopy(pvdPathL, 0, image, pvdPathLLba * SECTOR_SIZE, pvdPathL.length);
        System.arraycopy(pvdPathM, 0, image, pvdPathMLba * SECTOR_SIZE, pvdPathM.length);
        System.arraycopy(svdPathL, 0, image, svdPathLLba * SECTOR_SIZE, svdPathL.length);
        System.arraycopy(svdPathM, 0, image, svdPathMLba * SECTOR_SIZE, svdPathM.length);
        System.arraycopy(fileData, 0, image, fileDataLba * SECTOR_SIZE, fileData.length);
        return image;
    }

    private static void writeVolumeDescriptor(
            byte[] image,
            int lba,
            boolean joliet,
            int volumeSpaceSectors,
            int rootLba,
            int pathLLba,
            int pathMLba
    ) {
        int off = lba * SECTOR_SIZE;
        image[off] = (byte) (joliet ? 2 : 1);
        byte[] cd001 = "CD001".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(cd001, 0, image, off + 1, cd001.length);
        image[off + 6] = 1; // Version

        if (joliet) {
            fillSpaceU16Be(image, off + 8, 32, "WIN32");
            fillSpaceU16Be(image, off + 40, 32, VOLUME_ID);
            // Joliet UCS-2 Level 3 escape sequence at offset 88: %/E
            image[off + 88] = 0x25;
            image[off + 89] = 0x2F;
            image[off + 90] = 0x45;
            fillSpaceU16Be(image, off + 190, 128, VOLUME_ID);
            fillSpaceU16Be(image, off + 318, 128, "KRYVANTA");
            fillSpaceU16Be(image, off + 446, 128, "VIREXON");
            fillSpaceU16Be(image, off + 574, 128, "VIREXON");
        } else {
            fillSpaceAscii(image, off + 8, 32, "WIN32");
            fillSpaceAscii(image, off + 40, 32, VOLUME_ID);
            fillSpaceAscii(image, off + 190, 128, VOLUME_ID);
            fillSpaceAscii(image, off + 318, 128, "KRYVANTA");
            fillSpaceAscii(image, off + 446, 128, "VIREXON");
            fillSpaceAscii(image, off + 574, 128, "VIREXON");
        }

        putBoth32(image, off + 80, volumeSpaceSectors);
        putBoth16(image, off + 120, 1); // Volume set size
        putBoth16(image, off + 124, 1); // Volume sequence number
        putBoth16(image, off + 128, SECTOR_SIZE); // Logical block size
        putBoth32(image, off + 132, 10); // Path table size (root entry)
        putLe32(image, off + 140, pathLLba);
        putBe32(image, off + 148, pathMLba);

        byte[] rootRecord = buildDirectoryRecord(rootLba, SECTOR_SIZE, true, new byte[]{0});
        System.arraycopy(rootRecord, 0, image, off + 156, rootRecord.length);

        byte[] ts = "2026120612000000".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(ts, 0, image, off + 813, 16);
        System.arraycopy(ts, 0, image, off + 830, 16);
        Arrays.fill(image, off + 847, off + 863, (byte) '0');
        Arrays.fill(image, off + 864, off + 880, (byte) '0');
        image[off + 881] = 1; // File structure version
    }

    private static void writeTerminatorDescriptor(byte[] image, int lba) {
        int off = lba * SECTOR_SIZE;
        image[off] = (byte) 0xFF;
        byte[] cd001 = "CD001".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(cd001, 0, image, off + 1, cd001.length);
        image[off + 6] = 1;
    }

    private static byte[] buildDirectorySector(int selfLba, int fileLba, int fileLen, byte[] fileNameBytes) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(SECTOR_SIZE);
        byte[] dot = buildDirectoryRecord(selfLba, SECTOR_SIZE, true, new byte[]{0});
        byte[] dotdot = buildDirectoryRecord(selfLba, SECTOR_SIZE, true, new byte[]{1});
        byte[] fileRec = buildDirectoryRecord(fileLba, fileLen, false, fileNameBytes);
        out.write(dot, 0, dot.length);
        out.write(dotdot, 0, dotdot.length);
        out.write(fileRec, 0, fileRec.length);
        byte[] full = new byte[SECTOR_SIZE];
        byte[] used = out.toByteArray();
        System.arraycopy(used, 0, full, 0, used.length);
        return full;
    }

    private static byte[] buildDirectoryRecord(int extentLba, int dataLen, boolean isDir, byte[] fileId) {
        int len = 33 + fileId.length;
        if ((len & 1) != 0) {
            len++;
        }
        byte[] rec = new byte[len];
        rec[0] = (byte) len;
        putBoth32(rec, 2, extentLba);
        putBoth32(rec, 10, dataLen);
        // Recording date/time (years since 1900)
        rec[18] = (byte) 126; // 2026
        rec[19] = 12;
        rec[20] = 6;
        rec[21] = 12;
        rec[22] = 0;
        rec[23] = 0;
        rec[24] = 0;
        rec[25] = (byte) (isDir ? 0x02 : 0x00);
        putBoth16(rec, 28, 1); // Volume sequence number
        rec[32] = (byte) fileId.length;
        System.arraycopy(fileId, 0, rec, 33, fileId.length);
        return rec;
    }

    private static byte[] buildRootPathTable(int rootLba, boolean bigEndian, boolean joliet) {
        // Root entry: len(1)=1 or 2, extAttrLen(1)=0, extentLba(4), parentDirNum(2)=1, name(1 or 2)=0x00
        byte[] table = new byte[10];
        if (joliet) {
            // Even in Joliet path tables, the root directory identifier is length 1, byte 0x00 (or 2 bytes 0x00,0x00 = 10 bytes total)
            table[0] = 1;
        } else {
            table[0] = 1;
        }
        if (bigEndian) {
            putBe32(table, 2, rootLba);
            table[6] = 0;
            table[7] = 1;
        } else {
            putLe32(table, 2, rootLba);
            table[6] = 1;
            table[7] = 0;
        }
        return table;
    }

    private static void fillSpaceAscii(byte[] dst, int offset, int len, String value) {
        Arrays.fill(dst, offset, offset + len, (byte) ' ');
        byte[] bytes = value.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(bytes, 0, dst, offset, Math.min(len, bytes.length));
    }

    private static void fillSpaceU16Be(byte[] dst, int offset, int len, String value) {
        for (int i = 0; i + 1 < len; i += 2) {
            dst[offset + i] = 0x00;
            dst[offset + i + 1] = (byte) ' ';
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_16BE);
        int copyLen = Math.min(len - (len & 1), bytes.length);
        System.arraycopy(bytes, 0, dst, offset, copyLen);
    }

    private static void putBoth16(byte[] dst, int off, int val) {
        dst[off] = (byte) (val & 0xFF);
        dst[off + 1] = (byte) ((val >>> 8) & 0xFF);
        dst[off + 2] = (byte) ((val >>> 8) & 0xFF);
        dst[off + 3] = (byte) (val & 0xFF);
    }

    private static void putBoth32(byte[] dst, int off, int val) {
        putLe32(dst, off, val);
        putBe32(dst, off + 4, val);
    }

    private static void putLe32(byte[] dst, int off, int val) {
        dst[off] = (byte) (val & 0xFF);
        dst[off + 1] = (byte) ((val >>> 8) & 0xFF);
        dst[off + 2] = (byte) ((val >>> 16) & 0xFF);
        dst[off + 3] = (byte) ((val >>> 24) & 0xFF);
    }

    private static void putBe32(byte[] dst, int off, int val) {
        dst[off] = (byte) ((val >>> 24) & 0xFF);
        dst[off + 1] = (byte) ((val >>> 16) & 0xFF);
        dst[off + 2] = (byte) ((val >>> 8) & 0xFF);
        dst[off + 3] = (byte) (val & 0xFF);
    }
}
