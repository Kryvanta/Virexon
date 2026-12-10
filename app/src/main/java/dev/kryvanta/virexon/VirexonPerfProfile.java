// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon;

import java.util.Map;

/**
 * Quick performance presets mapping DXVK frame cap and Box64 dynarec flags cleanly.
 */
public enum VirexonPerfProfile {
    POWER_SAVER("power_saver"),
    BALANCED("balanced"),
    GAMING("gaming");

    public static final String PREF_KEY = "virexon_perf_profile";

    public final String key;

    VirexonPerfProfile(String key) {
        this.key = key;
    }

    public static VirexonPerfProfile fromKey(String raw) {
        if (raw == null) return BALANCED;
        for (VirexonPerfProfile p : values()) {
            if (p.key.equalsIgnoreCase(raw.trim())) {
                return p;
            }
        }
        return BALANCED;
    }

    public static void applyToEnvVars(String profileKey, Map<String, String> envVars) {
        if (envVars == null) return;
        VirexonPerfProfile profile = fromKey(profileKey);
        switch (profile) {
            case POWER_SAVER:
                envVars.put("DXVK_FRAME_RATE", "30");
                envVars.put("BOX64_DYNAREC_SAFEFLAGS", "2");
                envVars.put("BOX64_DYNAREC_STRONGMEM", "1");
                break;
            case GAMING:
                envVars.put("DXVK_FRAME_RATE", "0");
                envVars.put("BOX64_DYNAREC_BIGBLOCK", "3");
                envVars.put("BOX64_DYNAREC_STRONGMEM", "0");
                envVars.put("BOX64_DYNAREC_FASTNAN", "1");
                envVars.put("BOX64_DYNAREC_FASTROUND", "1");
                envVars.put("MESA_NO_ERROR", "1");
                break;
            case BALANCED:
            default:
                envVars.put("DXVK_FRAME_RATE", "60");
                envVars.put("BOX64_DYNAREC_BIGBLOCK", "1");
                envVars.put("BOX64_DYNAREC_SAFEFLAGS", "1");
                envVars.put("BOX64_DYNAREC_STRONGMEM", "1");
                envVars.put("MESA_NO_ERROR", "1");
                break;
        }
    }
}
