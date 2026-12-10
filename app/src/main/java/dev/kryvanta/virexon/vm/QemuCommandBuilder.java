// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Builds deterministic qemu-system-aarch64 launch arguments and root/non-root command lines.
 */
public final class QemuCommandBuilder {

    public static final int DEFAULT_TCG_TB_SIZE_MB = 384;

    private QemuCommandBuilder() {}

    public static int computeRecommendedTbSizeMb(long hostTotalRamBytes, int vmRamMb) {
        if (hostTotalRamBytes <= 0L) {
            return vmRamMb >= 4096 ? 384 : 256;
        }
        long hostRamMb = hostTotalRamBytes / (1024L * 1024L);
        long headroomMb = hostRamMb - vmRamMb;
        if (hostRamMb >= 14336 && headroomMb >= 6144) {
            return 768;
        }
        if (hostRamMb >= 10240 && headroomMb >= 3072) {
            return 512;
        }
        if (hostRamMb >= 6144 && headroomMb >= 2048) {
            return 384;
        }
        return 256;
    }

    public static List<String> buildArguments(
            WindowsVmConfig config,
            VirexonVirtualizationProbe.AccelMode mode,
            String qemuBinaryPath,
            String shareQemuDirPath,
            String edk2CodePath,
            String serialLogPath
    ) {
        return buildArguments(config, mode, qemuBinaryPath, shareQemuDirPath, edk2CodePath, serialLogPath, null);
    }

    public static List<String> buildArguments(
            WindowsVmConfig config,
            VirexonVirtualizationProbe.AccelMode mode,
            String qemuBinaryPath,
            String shareQemuDirPath,
            String edk2CodePath,
            String serialLogPath,
            String audioSocketPath
    ) {
        return buildArguments(config, mode, qemuBinaryPath, shareQemuDirPath, edk2CodePath, serialLogPath, audioSocketPath, 0);
    }

    public static List<String> buildArguments(
            WindowsVmConfig config,
            VirexonVirtualizationProbe.AccelMode mode,
            String qemuBinaryPath,
            String shareQemuDirPath,
            String edk2CodePath,
            String serialLogPath,
            String audioSocketPath,
            int qmpPort
    ) {
        return buildArguments(config, mode, qemuBinaryPath, shareQemuDirPath, edk2CodePath, serialLogPath,
                audioSocketPath, qmpPort, DEFAULT_TCG_TB_SIZE_MB);
    }

    public static List<String> buildArguments(
            WindowsVmConfig config,
            VirexonVirtualizationProbe.AccelMode mode,
            String qemuBinaryPath,
            String shareQemuDirPath,
            String edk2CodePath,
            String serialLogPath,
            String audioSocketPath,
            int qmpPort,
            int tcgTbSizeMb
    ) {
        int tbSizeMb = Math.max(128, Math.min(768, tcgTbSizeMb));
        List<String> args = new ArrayList<>();
        args.add(qemuBinaryPath);
        if (shareQemuDirPath != null && !shareQemuDirPath.isEmpty()) {
            args.add("-L");
            args.add(shareQemuDirPath);
        }

        if (mode != null && mode.usesKvm) {
            args.add("-machine");
            args.add("virt,gic-version=max,highmem=on");
            args.add("-accel");
            args.add("kvm");
            args.add("-cpu");
            args.add("host");
        } else {
            args.add("-machine");
            args.add("virt,gic-version=3,highmem=on");
            args.add("-accel");
            args.add("tcg,thread=multi,tb-size=" + tbSizeMb);
            args.add("-cpu");
            args.add("max,pauth=off,sve=off,sme=off");
        }

        int cores = Math.max(1, config.cpuCores);
        args.add("-m");
        args.add(String.valueOf(Math.max(1024, config.ramMb)));
        args.add("-smp");
        args.add("cpus=" + cores + ",sockets=1,cores=" + cores + ",threads=1");
        args.add("-rtc");
        args.add("base=localtime,clock=host");

        args.add("-drive");
        args.add("if=pflash,format=raw,readonly=on,file=" + escapeQemuOptValue(edk2CodePath));
        args.add("-drive");
        args.add("if=pflash,format=raw,file=" + escapeQemuOptValue(config.varsPath));

        // Windows 10/11 ARM64 UEFI requires ramfb GOP display until in-guest VirtIO/driver loads
        args.add("-device");
        args.add("ramfb");
        if (config.enableVirtioGpu) {
            args.add("-device");
            args.add("virtio-gpu-pci");
        }
        args.add("-device");
        args.add("qemu-xhci,id=xhci,p2=4,p3=4");
        args.add("-device");
        args.add("usb-kbd");
        args.add("-device");
        args.add("usb-tablet");
        args.add("-object");
        args.add("rng-random,filename=/dev/urandom,id=rng0");
        args.add("-device");
        args.add("virtio-rng-pci,rng=rng0");
        args.add("-device");
        args.add("virtio-balloon-pci");

        boolean hasIso = config.isoPath != null && !config.isoPath.trim().isEmpty();

        if (config.diskPath != null && !config.diskPath.trim().isEmpty()) {
            String fmt = inferDiskFormat(config.diskPath);
            String diskDriveOpt = "if=none,id=hd0,file=" + escapeQemuOptValue(config.diskPath)
                    + ",format=" + fmt + ",cache=writeback,aio=threads";
            if ("qcow2".equals(fmt)) {
                int l2CacheMb = Math.max(8, Math.min(32, (Math.max(64, config.diskSizeGb) + 7) / 8));
                diskDriveOpt += ",l2-cache-size=" + l2CacheMb + "M,discard=unmap,detect-zeroes=unmap";
            }
            args.add("-drive");
            args.add(diskDriveOpt);
            args.add("-device");
            args.add("nvme,id=nvme0,serial=virexon0");
            args.add("-device");
            args.add("nvme-ns,drive=hd0,bus=nvme0,nsid=1,bootindex=" + (hasIso ? "2" : "1"));
        }

        if (hasIso) {
            args.add("-drive");
            args.add("if=none,id=cd0,media=cdrom,format=raw,readonly=on,aio=threads,file=" + escapeQemuOptValue(config.isoPath.trim()));
            args.add("-device");
            args.add("usb-storage,id=" + QemuQmpClient.DEVICE_CD0 + ",drive=cd0,bootindex=1");
        } else {
            args.add("-drive");
            args.add("if=none,id=cd0,media=cdrom,readonly=on");
            args.add("-device");
            args.add("usb-storage,id=" + QemuQmpClient.DEVICE_CD0 + ",drive=cd0");
        }

        if (config.secondaryIsoPath != null && !config.secondaryIsoPath.trim().isEmpty()) {
            args.add("-drive");
            args.add("if=none,id=cd1,media=cdrom,format=raw,readonly=on,aio=threads,file=" + escapeQemuOptValue(config.secondaryIsoPath.trim()));
            args.add("-device");
            args.add("usb-storage,id=" + QemuQmpClient.DEVICE_CD1 + ",drive=cd1");
        } else {
            args.add("-drive");
            args.add("if=none,id=cd1,media=cdrom,readonly=on");
            args.add("-device");
            args.add("usb-storage,id=" + QemuQmpClient.DEVICE_CD1 + ",drive=cd1");
        }

        if (config.sharedFolderPath != null && !config.sharedFolderPath.trim().isEmpty()) {
            args.add("-drive");
            args.add("if=none,id=share0,format=raw,readonly=on,file=fat:ro:" + escapeQemuOptValue(config.sharedFolderPath.trim()));
            args.add("-device");
            args.add("usb-storage,drive=share0");
        }

        if (config.enableNetwork) {
            args.add("-netdev");
            args.add("user,id=net0");
            args.add("-device");
            args.add("e1000,netdev=net0");
        } else {
            args.add("-nic");
            args.add("none");
        }

        if (config.enableAudio && audioSocketPath != null && !audioSocketPath.trim().isEmpty()) {
            args.add("-audiodev");
            args.add("pa,id=snd0,server=unix:" + audioSocketPath.trim() + ",out.buffer-length=40000");
            args.add("-device");
            args.add("intel-hda");
            args.add("-device");
            args.add("hda-output,audiodev=snd0");
        }

        int vncDisplay = Math.max(0, config.vncPort - 5900);
        args.add("-vnc");
        args.add("127.0.0.1:" + vncDisplay);
        if (qmpPort > 0) {
            args.add("-qmp");
            args.add("tcp:127.0.0.1:" + qmpPort + ",server=on,wait=off");
        }
        if (serialLogPath != null && !serialLogPath.isEmpty()) {
            args.add("-serial");
            args.add("file:" + serialLogPath);
        }
        args.add("-display");
        args.add("none");
        if (config.extraQemuArgs != null && !config.extraQemuArgs.trim().isEmpty()) {
            args.addAll(splitExtraArgs(config.extraQemuArgs));
        }
        return args;
    }

    public static List<String> splitExtraArgs(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        StringBuilder current = new StringBuilder();
        boolean inSingle = false;
        boolean inDouble = false;
        boolean hasToken = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
                hasToken = true;
            } else if (c == '"' && !inSingle) {
                inDouble = !inDouble;
                hasToken = true;
            } else if (Character.isWhitespace(c) && !inSingle && !inDouble) {
                if (hasToken) {
                    out.add(current.toString());
                    current.setLength(0);
                    hasToken = false;
                }
            } else {
                current.append(c);
                hasToken = true;
            }
        }
        if (hasToken) {
            out.add(current.toString());
        }
        return out;
    }

    public static String inferDiskFormat(String diskPath) {
        if (diskPath == null) return "qcow2";
        String lower = diskPath.toLowerCase(Locale.US);
        if (lower.endsWith(".vhdx")) return "vhdx";
        if (lower.endsWith(".vhd")) return "vpc";
        if (lower.endsWith(".vdi")) return "vdi";
        if (lower.endsWith(".vmdk")) return "vmdk";
        if (lower.endsWith(".img") || lower.endsWith(".raw")) return "raw";
        return "qcow2";
    }

    public static String buildShellCommandForRoot(
            String libDir,
            String tmpDir,
            List<String> qemuArgs,
            String pidFilePath,
            boolean niceBoost
    ) {
        return buildShellCommandForRoot(libDir, tmpDir, qemuArgs, pidFilePath, niceBoost, null);
    }

    public static String buildShellCommandForRoot(
            String libDir,
            String tmpDir,
            List<String> qemuArgs,
            String pidFilePath,
            boolean niceBoost,
            String cpuAffinityMask
    ) {
        StringBuilder cmdSb = new StringBuilder();
        if (niceBoost) {
            cmdSb.append("nice -n -5 ");
        }
        for (int i = 0; i < qemuArgs.size(); i++) {
            if (i > 0) cmdSb.append(' ');
            cmdSb.append(shellQuote(qemuArgs.get(i)));
        }
        String execCmd = cmdSb.toString();

        StringBuilder sb = new StringBuilder();
        sb.append("export LD_LIBRARY_PATH=").append(shellQuote(libDir)).append("; ");
        if (tmpDir != null && !tmpDir.isEmpty()) {
            sb.append("export TMPDIR=").append(shellQuote(tmpDir)).append("; ");
        }
        sb.append("export G_SLICE=always-malloc; ");
        sb.append("echo $$ > ").append(shellQuote(pidFilePath)).append("; ");
        if (cpuAffinityMask != null && cpuAffinityMask.matches("[0-9a-fA-F]+")) {
            sb.append("if command -v taskset >/dev/null 2>&1; then exec taskset ")
                    .append(cpuAffinityMask).append(' ').append(execCmd)
                    .append("; else exec ").append(execCmd).append("; fi");
        } else {
            sb.append("exec ").append(execCmd);
        }
        return sb.toString();
    }

    public static String shellQuote(String arg) {
        if (arg == null) return "''";
        return "'" + arg.replace("'", "'\"'\"'") + "'";
    }

    private static String escapeQemuOptValue(String val) {
        return val == null ? "" : val.replace(",", ",,");
    }
}
