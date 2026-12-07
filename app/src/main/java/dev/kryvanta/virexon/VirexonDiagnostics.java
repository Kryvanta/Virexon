// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon;

import android.content.Context;

import com.winlator.cmod.BuildConfig;

import java.util.List;
import java.util.Locale;

import dev.kryvanta.virexon.privilege.VirexonPrivilegeManager;
import dev.kryvanta.virexon.vm.QemuRuntimeInstaller;
import dev.kryvanta.virexon.vm.VirexonVirtualizationProbe;
import dev.kryvanta.virexon.vm.WindowsVmConfig;

/**
 * Generates a one-tap plaintext diagnostic summary for Virexon support and debugging.
 */
public final class VirexonDiagnostics {

    private VirexonDiagnostics() {}

    public static String buildReport(
            Context context,
            VirexonVirtualizationProbe.ProbeResult probe,
            VirexonPrivilegeManager.PrivilegeSnapshot priv,
            List<WindowsVmConfig> vms
    ) {
        VirexonHardwareProbe.HardwareSummary hw = VirexonHardwareProbe.read(context);
        VirexonTelemetry.Snapshot telemetry = VirexonTelemetry.sample(context);

        StringBuilder sb = new StringBuilder();
        sb.append("Virexon Diagnostics v").append(BuildConfig.VERSION_NAME)
                .append(" (").append(BuildConfig.VERSION_CODE).append(")\n");
        sb.append("Device: ").append(hw.deviceModel).append(" / ").append(hw.socLabel)
                .append(" / ").append(hw.cpuCores).append(" CPU\n");
        sb.append("OS: ").append(hw.androidVersion).append('\n');
        sb.append("GPU: ").append(hw.gpuStatus).append('\n');
        sb.append("RAM: ").append(telemetry.ramUsedMb).append(" / ").append(telemetry.ramTotalMb).append(" MB");
        if (telemetry.batteryTempC != null) {
            sb.append(String.format(Locale.US, " | Temp: %.1fC (%s)", telemetry.batteryTempC, telemetry.thermalLevel.name()));
        }
        sb.append('\n');

        if (priv != null) {
            sb.append("Privilege: ").append(priv.tier.label)
                    .append(" | Phantom Killer: ").append(priv.phantomDetail).append('\n');
        }
        if (probe != null) {
            sb.append("Accel: ").append(probe.recommendedMode.displayLabel)
                    .append(" | /dev/kvm=").append(probe.kvmRootAccessible ? "ready" : (probe.kvmExists ? "restricted" : "none"))
                    .append(" | /dev/gunyah=").append(probe.gunyahExists)
                    .append(" | Kernel=").append(probe.kernelRelease).append('\n');
        }
        sb.append("QEMU Runtime (").append(QemuRuntimeInstaller.RUNTIME_VERSION).append("): ")
                .append(QemuRuntimeInstaller.isInstalled(context) ? "ready" : "pending unpack").append('\n');

        int count = vms != null ? vms.size() : 0;
        sb.append("Windows VMs (").append(count).append("):\n");
        if (vms != null) {
            for (WindowsVmConfig vm : vms) {
                sb.append("  - ").append(vm.name)
                        .append(" [").append(vm.osPreset)
                        .append(", ").append(vm.ramMb).append("MB")
                        .append(", ").append(vm.cpuCores).append(" CPU")
                        .append(", ").append(vm.diskSizeGb).append("GB]\n");
            }
        }
        return sb.toString().trim();
    }
}
