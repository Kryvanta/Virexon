// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Persistent configuration for a Windows 10/11 ARM64 (or ARM64 UEFI) virtual machine.
 */
public final class WindowsVmConfig {

    public static final String PRESET_WIN11_ARM64 = "Windows 11 ARM64";
    public static final String PRESET_WIN10_ARM64 = "Windows 10 ARM64";
    public static final String PRESET_UEFI_SHELL = "ARM64 UEFI";

    public final String id;
    public String name;
    public String osPreset;
    public int ramMb;
    public int cpuCores;
    public int diskSizeGb;
    public String diskPath;
    public String isoPath;
    public String secondaryIsoPath;
    public String varsPath;
    public VirexonVirtualizationProbe.AccelPreference accelPreference;
    public boolean enableNetwork;
    public boolean enableAudio;
    public boolean enableVirtioGpu;
    public boolean autoBypassWin11Checks;
    public String sharedFolderPath;
    public String extraQemuArgs;
    public int vncPort;

    public WindowsVmConfig(String id) {
        this.id = id;
        this.name = "Windows 11 ARM";
        this.osPreset = PRESET_WIN11_ARM64;
        this.ramMb = 4096;
        this.cpuCores = 4;
        this.diskSizeGb = 64;
        this.diskPath = "";
        this.isoPath = "";
        this.secondaryIsoPath = "";
        this.varsPath = "";
        this.accelPreference = VirexonVirtualizationProbe.AccelPreference.AUTO;
        this.enableNetwork = true;
        this.enableAudio = true;
        this.enableVirtioGpu = false;
        this.autoBypassWin11Checks = true;
        this.sharedFolderPath = "";
        this.extraQemuArgs = "";
        this.vncPort = 5900;
    }

    public JSONObject toJson() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("id", id);
        obj.put("name", name);
        obj.put("osPreset", osPreset);
        obj.put("ramMb", ramMb);
        obj.put("cpuCores", cpuCores);
        obj.put("diskSizeGb", diskSizeGb);
        obj.put("diskPath", diskPath != null ? diskPath : "");
        obj.put("isoPath", isoPath != null ? isoPath : "");
        obj.put("secondaryIsoPath", secondaryIsoPath != null ? secondaryIsoPath : "");
        obj.put("varsPath", varsPath != null ? varsPath : "");
        obj.put("accelPreference", accelPreference != null ? accelPreference.key : "auto");
        obj.put("enableNetwork", enableNetwork);
        obj.put("enableAudio", enableAudio);
        obj.put("enableVirtioGpu", enableVirtioGpu);
        obj.put("autoBypassWin11Checks", autoBypassWin11Checks);
        obj.put("sharedFolderPath", sharedFolderPath != null ? sharedFolderPath : "");
        obj.put("extraQemuArgs", extraQemuArgs != null ? extraQemuArgs : "");
        obj.put("vncPort", vncPort);
        return obj;
    }

    public static WindowsVmConfig fromJson(JSONObject obj) {
        String id = obj.optString("id", "vm-1");
        WindowsVmConfig cfg = new WindowsVmConfig(id);
        cfg.name = obj.optString("name", "Windows 11 ARM");
        cfg.osPreset = obj.optString("osPreset", PRESET_WIN11_ARM64);
        cfg.ramMb = Math.max(1024, obj.optInt("ramMb", 4096));
        cfg.cpuCores = Math.max(1, Math.min(8, obj.optInt("cpuCores", 4)));
        cfg.diskSizeGb = Math.max(4, obj.optInt("diskSizeGb", 64));
        cfg.diskPath = obj.optString("diskPath", "");
        cfg.isoPath = obj.optString("isoPath", "");
        cfg.secondaryIsoPath = obj.optString("secondaryIsoPath", "");
        cfg.varsPath = obj.optString("varsPath", "");
        cfg.accelPreference = VirexonVirtualizationProbe.AccelPreference.fromKey(
                obj.optString("accelPreference", "auto"));
        cfg.enableNetwork = obj.optBoolean("enableNetwork", true);
        cfg.enableAudio = obj.optBoolean("enableAudio", true);
        cfg.enableVirtioGpu = obj.optBoolean("enableVirtioGpu", false);
        cfg.autoBypassWin11Checks = obj.optBoolean("autoBypassWin11Checks", true);
        cfg.sharedFolderPath = obj.optString("sharedFolderPath", "");
        cfg.extraQemuArgs = obj.optString("extraQemuArgs", "");
        cfg.vncPort = obj.optInt("vncPort", 5900);
        return cfg;
    }
}
