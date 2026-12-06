// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import java.io.File;

import dev.kryvanta.virexon.privilege.ShellProcessRunner;

/**
 * Probes host root (KernelSU/Magisk), /dev/kvm, /dev/gunyah, and resolves VM acceleration mode.
 */
public final class VirexonVirtualizationProbe {

    public enum AccelPreference {
        AUTO("auto"),
        KVM_ROOT("kvm_root"),
        TCG_ROOT_BOOST("tcg_root_boost"),
        TCG_NON_ROOT("tcg_non_root");

        public final String key;

        AccelPreference(String key) {
            this.key = key;
        }

        public static AccelPreference fromKey(String key) {
            if (key != null) {
                for (AccelPreference pref : values()) {
                    if (pref.key.equalsIgnoreCase(key.trim())) {
                        return pref;
                    }
                }
            }
            return AUTO;
        }
    }

    public enum AccelMode {
        KVM_NATIVE("kvm_native", false, true, "KVM Native"),
        KVM_ROOT("kvm_root", true, true, "KVM (Root)"),
        TCG_ROOT_BOOST("tcg_root_boost", true, false, "TCG Multi-Thread (Root Boost)"),
        TCG_NON_ROOT("tcg_non_root", false, false, "TCG Multi-Thread (Non-Root)");

        public final String key;
        public final boolean requiresRoot;
        public final boolean usesKvm;
        public final String displayLabel;

        AccelMode(String key, boolean requiresRoot, boolean usesKvm, String displayLabel) {
            this.key = key;
            this.requiresRoot = requiresRoot;
            this.usesKvm = usesKvm;
            this.displayLabel = displayLabel;
        }
    }

    public static final class ProbeResult {
        public final boolean rootAvailable;
        public final String rootIdentity;
        public final boolean kvmExists;
        public final boolean kvmDirectRw;
        public final boolean kvmRootAccessible;
        public final boolean gunyahExists;
        public final String kernelRelease;
        public final int cpuCores;
        public final AccelMode recommendedMode;

        public ProbeResult(
                boolean rootAvailable,
                String rootIdentity,
                boolean kvmExists,
                boolean kvmDirectRw,
                boolean kvmRootAccessible,
                boolean gunyahExists,
                String kernelRelease,
                int cpuCores,
                AccelMode recommendedMode
        ) {
            this.rootAvailable = rootAvailable;
            this.rootIdentity = rootIdentity;
            this.kvmExists = kvmExists;
            this.kvmDirectRw = kvmDirectRw;
            this.kvmRootAccessible = kvmRootAccessible;
            this.gunyahExists = gunyahExists;
            this.kernelRelease = kernelRelease;
            this.cpuCores = cpuCores;
            this.recommendedMode = recommendedMode;
        }
    }

    private VirexonVirtualizationProbe() {}

    public static ProbeResult probe() {
        File kvmFile = new File("/dev/kvm");
        boolean kvmDirectExists = kvmFile.exists();
        boolean kvmDirectRw = kvmDirectExists && kvmFile.canRead() && kvmFile.canWrite();

        String rootId = runSuCheck("id");
        boolean rootAvailable = rootId != null && rootId.contains("uid=0");

        boolean kvmRootAccessible = kvmDirectRw;
        boolean kvmExists = kvmDirectExists;
        if (rootAvailable && !kvmDirectRw) {
            String out = runSuCheck("if [ -c /dev/kvm ]; then echo KVM_OK; fi");
            if (out != null && out.contains("KVM_OK")) {
                kvmExists = true;
                kvmRootAccessible = true;
            }
        }

        boolean gunyahExists = new File("/dev/gunyah").exists();
        if (!gunyahExists && rootAvailable) {
            String out = runSuCheck("if [ -c /dev/gunyah ]; then echo GUNYAH_OK; fi");
            gunyahExists = out != null && out.contains("GUNYAH_OK");
        }

        String kernel = System.getProperty("os.version");
        if (kernel == null || kernel.trim().isEmpty()) {
            kernel = "Linux aarch64";
        }
        int cores = Math.max(1, Runtime.getRuntime().availableProcessors());

        ProbeResult base = new ProbeResult(
                rootAvailable,
                rootId != null ? rootId.trim() : "",
                kvmExists,
                kvmDirectRw,
                kvmRootAccessible,
                gunyahExists,
                kernel.trim(),
                cores,
                AccelMode.TCG_NON_ROOT
        );
        AccelMode recommended = resolveMode(base, AccelPreference.AUTO);
        return new ProbeResult(
                base.rootAvailable,
                base.rootIdentity,
                base.kvmExists,
                base.kvmDirectRw,
                base.kvmRootAccessible,
                base.gunyahExists,
                base.kernelRelease,
                base.cpuCores,
                recommended
        );
    }

    public static AccelMode resolveMode(ProbeResult probe, AccelPreference preference) {
        AccelPreference pref = preference != null ? preference : AccelPreference.AUTO;
        if (probe == null) {
            return AccelMode.TCG_NON_ROOT;
        }
        switch (pref) {
            case TCG_NON_ROOT:
                return AccelMode.TCG_NON_ROOT;
            case KVM_ROOT:
                if (probe.kvmDirectRw) {
                    return AccelMode.KVM_NATIVE;
                }
                if (probe.rootAvailable && probe.kvmRootAccessible) {
                    return AccelMode.KVM_ROOT;
                }
                return probe.rootAvailable ? AccelMode.TCG_ROOT_BOOST : AccelMode.TCG_NON_ROOT;
            case TCG_ROOT_BOOST:
                return probe.rootAvailable ? AccelMode.TCG_ROOT_BOOST : AccelMode.TCG_NON_ROOT;
            case AUTO:
            default:
                if (probe.kvmDirectRw) {
                    return AccelMode.KVM_NATIVE;
                }
                if (probe.rootAvailable && probe.kvmRootAccessible) {
                    return AccelMode.KVM_ROOT;
                }
                if (probe.rootAvailable) {
                    return AccelMode.TCG_ROOT_BOOST;
                }
                return AccelMode.TCG_NON_ROOT;
        }
    }

    private static String runSuCheck(String shellCmd) {
        ShellProcessRunner.Result res = ShellProcessRunner.runSu(shellCmd, 1500L, "virexon-probe");
        return res.exitCode == 0 ? res.stdout : null;
    }
}
