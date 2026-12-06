// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class QemuCommandBuilderTest {

    @Test
    public void buildsTcgCommandWithRamfbNvmeIsoAndVnc() {
        WindowsVmConfig cfg = new WindowsVmConfig("vm-1");
        cfg.ramMb = 3072;
        cfg.cpuCores = 4;
        cfg.diskPath = "/data/user/0/dev.kryvanta.virexon/files/vms/vm-1/disk.qcow2";
        cfg.varsPath = "/data/user/0/dev.kryvanta.virexon/files/vms/vm-1/edk2-vars.fd";
        cfg.isoPath = "/sdcard/Download/Win11_ARM64.iso";
        cfg.vncPort = 5900;

        List<String> args = QemuCommandBuilder.buildArguments(
                cfg,
                VirexonVirtualizationProbe.AccelMode.TCG_ROOT_BOOST,
                "/data/qemu/bin/qemu-system-aarch64",
                "/data/qemu/share/qemu",
                "/data/qemu/share/qemu/edk2-aarch64-code.fd",
                "/data/vms/vm-1/serial.log"
        );
        String joined = String.join(" ", args);
        assertTrue(joined.contains("-machine virt,gic-version=3"));
        assertTrue(joined.contains("-accel tcg,thread=multi,tb-size=512"));
        assertTrue(joined.contains("-cpu cortex-a76"));
        assertTrue(joined.contains("-device ramfb"));
        assertTrue(joined.contains("format=qcow2"));
        assertTrue(joined.contains("file=/sdcard/Download/Win11_ARM64.iso"));
        assertTrue(joined.contains("-vnc 127.0.0.1:0"));
    }

    @Test
    public void buildsKvmCommandWhenKvmRootActive() {
        WindowsVmConfig cfg = new WindowsVmConfig("vm-2");
        cfg.diskPath = "/sdcard/Download/Win11.vhdx";
        cfg.varsPath = "/tmp/vars.fd";
        cfg.enableNetwork = false;

        List<String> args = QemuCommandBuilder.buildArguments(
                cfg,
                VirexonVirtualizationProbe.AccelMode.KVM_ROOT,
                "/data/qemu/bin/qemu-system-aarch64",
                "/data/qemu/share/qemu",
                "/data/qemu/share/qemu/edk2-aarch64-code.fd",
                ""
        );
        String joined = String.join(" ", args);
        assertTrue(joined.contains("-machine virt,gic-version=max"));
        assertTrue(joined.contains("-accel kvm"));
        assertTrue(joined.contains("-cpu host"));
        assertTrue(joined.contains("format=vhdx"));
        assertTrue(joined.contains("-nic none"));
    }

    @Test
    public void rootShellCommandEscapesPathsAndAddsNiceBoost() {
        List<String> args = java.util.Arrays.asList("/bin/qemu", "-name", "Win 11's VM");
        String cmd = QemuCommandBuilder.buildShellCommandForRoot(
                "/data/qemu/lib",
                "/data/vm/tmp",
                args,
                "/data/vm/qemu.pid",
                true
        );
        assertTrue(cmd.contains("export LD_LIBRARY_PATH='/data/qemu/lib'"));
        assertTrue(cmd.contains("echo $$ > '/data/vm/qemu.pid'"));
        assertTrue(cmd.contains("exec nice -n -5 '/bin/qemu' '-name' 'Win 11'\"'\"'s VM'"));
        assertEquals("vhdx", QemuCommandBuilder.inferDiskFormat("Image.VHDX"));
        assertEquals("raw", QemuCommandBuilder.inferDiskFormat("boot.img"));
    }

    @Test
    public void attachesSharedFolderAndExtraQemuArgsWhenSet() {
        WindowsVmConfig cfg = new WindowsVmConfig("vm-3");
        cfg.diskPath = "/data/vms/vm-3/disk.qcow2";
        cfg.varsPath = "/data/vms/vm-3/edk2-vars.fd";
        cfg.sharedFolderPath = "/sdcard/Download/VirexonShare";
        cfg.extraQemuArgs = "-rtc base=localtime -name \"My Win11\"";

        List<String> args = QemuCommandBuilder.buildArguments(
                cfg,
                VirexonVirtualizationProbe.AccelMode.TCG_NON_ROOT,
                "/bin/qemu-system-aarch64",
                "/share/qemu",
                "/share/qemu/edk2.fd",
                ""
        );
        String joined = String.join(" ", args);
        assertTrue(joined.contains("file=fat:ro:/sdcard/Download/VirexonShare"));
        assertTrue(joined.contains("usb-storage,drive=share0"));
        assertTrue(args.contains("-rtc"));
        assertTrue(args.contains("base=localtime"));
        assertTrue(args.contains("My Win11"));
    }

    @Test
    public void defaultWindows11ConfigUses64GbDisk() {
        WindowsVmConfig cfg = new WindowsVmConfig("vm-win11");
        assertEquals(64, cfg.diskSizeGb);
    }

    @Test
    public void detectsAndroidLinkerMissingLibraryErrors() {
        assertTrue(WindowsVmManager.isLinkerLibraryError(
                "CANNOT LINK EXECUTABLE \"/data/user/0/dev.kryvanta.virexon/files/qemu/bin/qemu-img\": "
                        + "library \"libzstd.so.1\" not found: needed by main executable"));
        assertFalse(WindowsVmManager.isLinkerLibraryError("qemu-img: Could not open disk"));
        assertFalse(WindowsVmManager.isLinkerLibraryError(null));
    }
}
