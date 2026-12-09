// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import android.content.Context;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.kryvanta.virexon.privilege.ShellProcessRunner;

/**
 * Manages Windows ARM64 VM directories, configs, sparse qcow2 disks, and UEFI NVRAM files.
 */
public final class WindowsVmManager {

    private static final Object VM_DIR_LOCK = new Object();

    private final Context context;
    private final File vmsRootDir;

    public WindowsVmManager(Context context) {
        this.context = context.getApplicationContext();
        this.vmsRootDir = new File(this.context.getFilesDir(), "vms");
    }

    public File getVmDir(String id) {
        return new File(vmsRootDir, id);
    }

    public List<WindowsVmConfig> listVms() {
        synchronized (VM_DIR_LOCK) {
            pruneOrphanVmDirs();
            if (!vmsRootDir.isDirectory()) {
                return Collections.emptyList();
            }
            File[] dirs = vmsRootDir.listFiles(File::isDirectory);
            if (dirs == null || dirs.length == 0) {
                return Collections.emptyList();
            }
            List<WindowsVmConfig> list = new ArrayList<>();
            for (File dir : dirs) {
                File cfgFile = new File(dir, "vm.json");
                if (cfgFile.isFile()) {
                    try {
                        String raw = new String(Files.readAllBytes(cfgFile.toPath()), StandardCharsets.UTF_8);
                        list.add(WindowsVmConfig.fromJson(new JSONObject(raw)));
                    } catch (Exception ignored) {
                        // Skip malformed entries safely
                    }
                }
            }
            list.sort(Comparator.comparing(vm -> vm.id));
            return list;
        }
    }

    public WindowsVmConfig loadVm(String id) {
        File cfgFile = new File(getVmDir(id), "vm.json");
        if (!cfgFile.isFile()) return null;
        try {
            String raw = new String(Files.readAllBytes(cfgFile.toPath()), StandardCharsets.UTF_8);
            return WindowsVmConfig.fromJson(new JSONObject(raw));
        } catch (Exception e) {
            return null;
        }
    }

    public WindowsVmConfig createVm(
            String name,
            String osPreset,
            int ramMb,
            int cpuCores,
            int diskSizeGb,
            String isoPath,
            String secondaryIsoPath,
            VirexonVirtualizationProbe.AccelPreference accelPreference,
            boolean enableNetwork,
            QemuRuntimeInstaller.ProgressCallback callback
    ) throws Exception {
        QemuRuntimeInstaller.installIfNeeded(context, callback);

        if (!vmsRootDir.exists() && !vmsRootDir.mkdirs()) {
            throw new IOException("Cannot create VM storage root");
        }
        if (vmsRootDir.getUsableSpace() < 256L * 1024L * 1024L) {
            throw new IOException("Insufficient storage: need at least 256 MB free");
        }
        final String id;
        final File vmDir;
        final File creatingMarker;
        synchronized (VM_DIR_LOCK) {
            id = nextVmId();
            vmDir = getVmDir(id);
            if (!vmDir.mkdirs()) {
                throw new IOException("Cannot create VM directory: " + vmDir);
            }
            creatingMarker = new File(vmDir, ".creating");
            try {
                creatingMarker.createNewFile();
            } catch (IOException ignored) {
            }
        }

        try {
            WindowsVmConfig cfg = new WindowsVmConfig(id);
            cfg.name = (name == null || name.trim().isEmpty()) ? ("Windows-ARM-" + id) : name.trim();
            cfg.osPreset = osPreset != null ? osPreset : WindowsVmConfig.PRESET_WIN11_ARM64;
            cfg.ramMb = Math.max(1024, ramMb);
            cfg.cpuCores = Math.max(1, Math.min(8, cpuCores));
            cfg.diskSizeGb = Math.max(4, diskSizeGb);
            cfg.isoPath = isoPath != null ? isoPath.trim() : "";
            cfg.secondaryIsoPath = secondaryIsoPath != null ? secondaryIsoPath.trim() : "";
            cfg.accelPreference = accelPreference != null
                    ? accelPreference
                    : VirexonVirtualizationProbe.AccelPreference.AUTO;
            cfg.enableNetwork = enableNetwork;
            cfg.vncPort = 5900;

            File diskFile = new File(vmDir, "disk.qcow2");
            cfg.diskPath = diskFile.getAbsolutePath();
            if (callback != null) {
                callback.onProgress("Creating sparse " + cfg.diskSizeGb + " GB qcow2 disk...");
            }
            createSparseQcow2Disk(diskFile, cfg.diskSizeGb);

            File varsFile = new File(vmDir, "edk2-vars.fd");
            cfg.varsPath = varsFile.getAbsolutePath();
            prepareVarsFile(varsFile);

            saveVm(cfg);
            return cfg;
        } catch (Exception e) {
            QemuRuntimeInstaller.deleteTreeNoFollow(vmDir);
            throw e;
        } finally {
            creatingMarker.delete();
        }
    }

    public File ensureAutounattendIso(WindowsVmConfig cfg) throws IOException {
        File vmDir = getVmDir(cfg.id);
        File isoFile = new File(vmDir, "autounattend.iso");
        boolean isManagedPath = cfg.secondaryIsoPath == null
                || cfg.secondaryIsoPath.trim().isEmpty()
                || cfg.secondaryIsoPath.trim().endsWith("autounattend.iso");
        if (cfg.autoBypassWin11Checks && isManagedPath) {
            WindowsAutounattendGenerator.writeAutounattendIso(isoFile);
            cfg.secondaryIsoPath = isoFile.getAbsolutePath();
        } else if (!cfg.autoBypassWin11Checks
                && cfg.secondaryIsoPath != null
                && cfg.secondaryIsoPath.trim().equals(isoFile.getAbsolutePath())) {
            cfg.secondaryIsoPath = "";
        }
        return isoFile;
    }

    public void saveVm(WindowsVmConfig cfg) throws Exception {
        File vmDir = getVmDir(cfg.id);
        if (!vmDir.exists()) {
            vmDir.mkdirs();
        }
        ensureAutounattendIso(cfg);
        File varsFile = new File(cfg.varsPath != null && !cfg.varsPath.isEmpty()
                ? cfg.varsPath : new File(vmDir, "edk2-vars.fd").getAbsolutePath());
        if (!varsFile.isFile()) {
            prepareVarsFile(varsFile);
            cfg.varsPath = varsFile.getAbsolutePath();
        }
        File cfgFile = new File(vmDir, "vm.json");
        try (FileOutputStream out = new FileOutputStream(cfgFile, false)) {
            out.write(cfg.toJson().toString(2).getBytes(StandardCharsets.UTF_8));
        }
    }

    public static final class VmSnapshot {
        public final String id;
        public final String tag;
        public final String vmSize;
        public final String date;
        public final String vmClock;

        public VmSnapshot(String id, String tag, String vmSize, String date, String vmClock) {
            this.id = id;
            this.tag = tag;
            this.vmSize = vmSize;
            this.date = date;
            this.vmClock = vmClock;
        }
    }

    public void deleteVm(String id) {
        synchronized (VM_DIR_LOCK) {
            QemuRuntimeInstaller.deleteTreeNoFollow(getVmDir(id));
        }
    }

    /**
     * Clones an existing VM (config, virtual disk if local, and UEFI vars) into a new vm-* slot.
     */
    public WindowsVmConfig cloneVm(WindowsVmConfig source, String newName) throws Exception {
        if (source == null) {
            throw new IllegalArgumentException("Source VM is null");
        }
        if (!vmsRootDir.exists() && !vmsRootDir.mkdirs()) {
            throw new IOException("Cannot create VM storage root");
        }
        File srcDisk = (source.diskPath != null && !source.diskPath.trim().isEmpty())
                ? new File(source.diskPath.trim())
                : null;
        long neededBytes = 128L * 1024L * 1024L;
        if (srcDisk != null && srcDisk.isFile()) {
            neededBytes += srcDisk.length();
        }
        if (vmsRootDir.getUsableSpace() < neededBytes) {
            throw new IOException("Insufficient free space to clone VM");
        }

        final String id;
        final File dstDir;
        final File creatingMarker;
        synchronized (VM_DIR_LOCK) {
            id = nextVmId();
            dstDir = getVmDir(id);
            if (!dstDir.mkdirs()) {
                throw new IOException("Cannot create clone directory: " + dstDir);
            }
            creatingMarker = new File(dstDir, ".creating");
            try {
                creatingMarker.createNewFile();
            } catch (IOException ignored) {
            }
        }
        try {
            WindowsVmConfig cloned = new WindowsVmConfig(id);
            cloned.name = (newName != null && !newName.trim().isEmpty())
                    ? newName.trim()
                    : (source.name + " (Copy)");
            cloned.osPreset = source.osPreset;
            cloned.ramMb = source.ramMb;
            cloned.cpuCores = source.cpuCores;
            cloned.diskSizeGb = source.diskSizeGb;
            cloned.isoPath = source.isoPath;
            cloned.secondaryIsoPath = "";
            cloned.accelPreference = source.accelPreference;
            cloned.enableNetwork = source.enableNetwork;
            cloned.enableAudio = source.enableAudio;
            cloned.enableVirtioGpu = source.enableVirtioGpu;
            cloned.autoBypassWin11Checks = source.autoBypassWin11Checks;
            cloned.sharedFolderPath = source.sharedFolderPath;
            cloned.extraQemuArgs = source.extraQemuArgs;
            cloned.vncPort = source.vncPort;

            if (srcDisk != null && srcDisk.isFile()) {
                File dstDisk = new File(dstDir, srcDisk.getName());
                QemuRuntimeInstaller.copyFile(srcDisk, dstDisk);
                cloned.diskPath = dstDisk.getAbsolutePath();
            } else {
                cloned.diskPath = source.diskPath;
            }

            File srcVars = (source.varsPath != null && !source.varsPath.trim().isEmpty())
                    ? new File(source.varsPath.trim())
                    : null;
            File dstVars = new File(dstDir, "edk2-vars.fd");
            if (srcVars != null && srcVars.isFile()) {
                QemuRuntimeInstaller.copyFile(srcVars, dstVars);
            } else {
                prepareVarsFile(dstVars);
            }
            cloned.varsPath = dstVars.getAbsolutePath();

            saveVm(cloned);
            return cloned;
        } catch (Exception e) {
            QemuRuntimeInstaller.deleteTreeNoFollow(dstDir);
            throw e;
        } finally {
            creatingMarker.delete();
        }
    }

    public List<VmSnapshot> listSnapshots(WindowsVmConfig cfg) throws Exception {
        File disk = requireQcow2Disk(cfg);
        String out = runQemuImg("snapshot", "-l", disk.getAbsolutePath());
        return parseSnapshotList(out);
    }

    public String createSnapshot(WindowsVmConfig cfg, String rawTag) throws Exception {
        File disk = requireQcow2Disk(cfg);
        String tag = sanitizeSnapshotName(rawTag);
        if (tag.isEmpty()) {
            throw new IllegalArgumentException("Snapshot name is empty");
        }
        runQemuImg("snapshot", "-c", tag, disk.getAbsolutePath());
        return tag;
    }

    public void restoreSnapshot(WindowsVmConfig cfg, String tag) throws Exception {
        File disk = requireQcow2Disk(cfg);
        String clean = sanitizeSnapshotName(tag);
        if (clean.isEmpty()) throw new IllegalArgumentException("Invalid snapshot name");
        runQemuImg("snapshot", "-a", clean, disk.getAbsolutePath());
    }

    public void deleteSnapshot(WindowsVmConfig cfg, String tag) throws Exception {
        File disk = requireQcow2Disk(cfg);
        String clean = sanitizeSnapshotName(tag);
        if (clean.isEmpty()) throw new IllegalArgumentException("Invalid snapshot name");
        runQemuImg("snapshot", "-d", clean, disk.getAbsolutePath());
    }

    private File requireQcow2Disk(WindowsVmConfig cfg) throws IOException {
        if (cfg == null || cfg.diskPath == null || cfg.diskPath.trim().isEmpty()) {
            throw new IOException("No VM disk configured");
        }
        File disk = new File(cfg.diskPath.trim());
        if (!disk.isFile()) {
            throw new IOException("VM disk file not found: " + disk.getAbsolutePath());
        }
        if (!disk.getName().toLowerCase(Locale.US).endsWith(".qcow2")) {
            throw new IOException("Snapshots require .qcow2 disk format");
        }
        return disk;
    }

    private String runQemuImg(String... extraArgs) throws Exception {
        return runQemuImgWithTimeout(45_000L, extraArgs);
    }

    public static boolean isLinkerLibraryError(String output) {
        return output != null
                && (output.contains("CANNOT LINK EXECUTABLE")
                || (output.contains("library \"") && output.contains("not found")));
    }

    private String runQemuImgWithTimeout(long timeoutMs, String... extraArgs) throws Exception {
        QemuRuntimeInstaller.installIfNeeded(context, null);
        File qemuImg = QemuRuntimeInstaller.getQemuImgBinary(context);
        File libDir = QemuRuntimeInstaller.getLibDir(context);
        List<String> cmd = new ArrayList<>();
        cmd.add(qemuImg.getAbsolutePath());
        Collections.addAll(cmd, extraArgs);
        Map<String, String> env = new HashMap<>();
        env.put("LD_LIBRARY_PATH", libDir.getAbsolutePath());
        ShellProcessRunner.Result res = ShellProcessRunner.run(cmd, env, timeoutMs, "virexon-qimg", true);
        if (res.exitCode != 0 && isLinkerLibraryError(res.stdout)) {
            QemuRuntimeInstaller.reinstall(context, null);
            res = ShellProcessRunner.run(cmd, env, timeoutMs, "virexon-qimg", true);
        }
        if (res.exitCode == -1) {
            throw new IOException("qemu-img timed out");
        }
        if (res.exitCode != 0) {
            throw new IOException("qemu-img failed (" + res.exitCode + "): " + res.stdout);
        }
        return res.stdout;
    }

    public static String sanitizeSnapshotName(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder();
        String trimmed = raw.trim();
        for (int i = 0; i < trimmed.length() && sb.length() < 40; i++) {
            char c = trimmed.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_') {
                sb.append(c);
            } else if (c == ' ' || c == '.') {
                sb.append('_');
            }
        }
        return sb.toString();
    }

    private static final Pattern SNAPSHOT_ROW_PATTERN = Pattern.compile(
            "^(\\d+)\\s+(\\S+)\\s+(.+?)\\s+(\\d{4}-\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2})\\s+(\\S+)"
    );

    public static List<VmSnapshot> parseSnapshotList(String output) {
        List<VmSnapshot> list = new ArrayList<>();
        if (output == null || output.trim().isEmpty()) return list;
        String[] lines = output.split("\\r?\\n");
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("Snapshot list") || line.startsWith("ID")) {
                continue;
            }
            Matcher m = SNAPSHOT_ROW_PATTERN.matcher(line);
            if (m.find()) {
                list.add(new VmSnapshot(
                        m.group(1),
                        m.group(2),
                        m.group(3).trim(),
                        m.group(4),
                        m.group(5)
                ));
                continue;
            }
            String[] cols = line.split("\\s+");
            if (cols.length >= 2 && cols[0].matches("\\d+")) {
                String id = cols[0];
                String tag = cols[1];
                String vmSize = cols.length >= 3 ? cols[2] : "";
                String date = cols.length >= 5 ? (cols[3] + " " + cols[4]) : (cols.length >= 4 ? cols[3] : "");
                String vmClock = cols.length >= 6 ? cols[5] : "";
                list.add(new VmSnapshot(id, tag, vmSize, date, vmClock));
            }
        }
        return list;
    }

    private void prepareVarsFile(File varsFile) throws IOException {
        File template = QemuRuntimeInstaller.getEdk2VarsTemplate(context);
        if (template.isFile()) {
            QemuRuntimeInstaller.copyFile(template, varsFile);
            QemuRuntimeInstaller.ensurePflashBank64MiB(varsFile);
        } else {
            QemuRuntimeInstaller.createBlankPflash64MiB(varsFile);
        }
    }

    private void createSparseQcow2Disk(File diskFile, int diskSizeGb) throws Exception {
        runQemuImgWithTimeout(
                20_000L,
                "create",
                "-f", "qcow2",
                "-o", "extended_l2=on,cluster_size=65536",
                diskFile.getAbsolutePath(),
                diskSizeGb + "G"
        );
        if (!diskFile.isFile()) {
            throw new IOException("qemu-img did not produce disk file: " + diskFile.getAbsolutePath());
        }
    }

    /**
     * Expands an existing qcow2 virtual disk in-place; shrinking is rejected to prevent data loss.
     */
    public void resizeQcow2Disk(WindowsVmConfig cfg, int newDiskSizeGb) throws Exception {
        if (cfg == null) {
            throw new IllegalArgumentException("VM config is null");
        }
        if (newDiskSizeGb <= cfg.diskSizeGb) {
            throw new IllegalArgumentException("Can only grow qcow2 disk (current: " + cfg.diskSizeGb + " GB)");
        }
        File disk = requireQcow2Disk(cfg);
        runQemuImgWithTimeout(20_000L, "resize", disk.getAbsolutePath(), newDiskSizeGb + "G");
        cfg.diskSizeGb = newDiskSizeGb;
    }

    /**
     * Reclaims sparse free blocks inside a qcow2 image via atomic qemu-img convert.
     */
    public long compactQcow2Disk(WindowsVmConfig cfg) throws Exception {
        File disk = requireQcow2Disk(cfg);
        long beforeBytes = disk.length();
        File parent = disk.getParentFile();
        if (parent != null && parent.getUsableSpace() < beforeBytes + (128L * 1024L * 1024L)) {
            throw new IOException("Insufficient free space to compact disk safely");
        }
        File compactFile = new File(parent, disk.getName() + ".compact.tmp");
        File backupFile = new File(parent, disk.getName() + ".compact.bak");
        if (compactFile.exists()) compactFile.delete();
        if (backupFile.exists()) backupFile.delete();
        try {
            runQemuImgWithTimeout(180_000L, "convert", "-O", "qcow2",
                    disk.getAbsolutePath(), compactFile.getAbsolutePath());
            if (!compactFile.isFile() || compactFile.length() == 0L) {
                throw new IOException("qemu-img convert produced empty output");
            }
            if (!disk.renameTo(backupFile)) {
                throw new IOException("Failed to stage original disk for replacement");
            }
            if (!compactFile.renameTo(disk)) {
                backupFile.renameTo(disk);
                throw new IOException("Failed to activate compacted disk");
            }
            backupFile.delete();
            long afterBytes = disk.length();
            return Math.max(0L, beforeBytes - afterBytes);
        } finally {
            if (compactFile.exists()) {
                compactFile.delete();
            }
        }
    }

    /**
     * Removes empty or broken orphan vm-* directories that have neither vm.json nor virtual disk files.
     */
    public int pruneOrphanVmDirs() {
        synchronized (VM_DIR_LOCK) {
            if (!vmsRootDir.isDirectory()) return 0;
            File[] dirs = vmsRootDir.listFiles(File::isDirectory);
            if (dirs == null || dirs.length == 0) return 0;
            int removed = 0;
            for (File dir : dirs) {
                if (!dir.getName().startsWith("vm-")) continue;
                if (new File(dir, ".creating").exists()) continue;
                if (new File(dir, "vm.json").isFile()) continue;
                if (containsDiskImage(dir)) continue;
                QemuRuntimeInstaller.deleteTreeNoFollow(dir);
                if (!dir.exists()) {
                    removed++;
                }
            }
            return removed;
        }
    }

    private static boolean containsDiskImage(File dir) {
        File[] entries = dir.listFiles();
        if (entries == null) return false;
        for (File f : entries) {
            if (f.isFile()) {
                String lower = f.getName().toLowerCase(Locale.US);
                if (lower.endsWith(".qcow2") || lower.endsWith(".vhdx") || lower.endsWith(".vhd")
                        || lower.endsWith(".img") || lower.endsWith(".raw")) {
                    return true;
                }
            }
        }
        return false;
    }

    private String nextVmId() {
        int n = 1;
        while (new File(vmsRootDir, "vm-" + n).exists()) {
            n++;
        }
        return "vm-" + n;
    }
}
