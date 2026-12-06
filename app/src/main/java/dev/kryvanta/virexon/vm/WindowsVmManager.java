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
        String id = nextVmId();
        File vmDir = getVmDir(id);
        if (!vmDir.mkdirs()) {
            throw new IOException("Cannot create VM directory: " + vmDir);
        }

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

        ensureAutounattendIso(cfg);
        saveVm(cfg);
        return cfg;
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
        QemuRuntimeInstaller.deleteTreeNoFollow(getVmDir(id));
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

    private String nextVmId() {
        int n = 1;
        while (new File(vmsRootDir, "vm-" + n).exists()) {
            n++;
        }
        return "vm-" + n;
    }
}
