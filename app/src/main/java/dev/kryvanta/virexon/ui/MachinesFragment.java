// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.ui;

import com.winlator.cmod.MainActivity;
import com.winlator.cmod.R;
import com.winlator.cmod.VirexonVmDisplayActivity;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Bundle;
import android.view.Display;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.winlator.cmod.core.FileUtils;
import com.winlator.cmod.core.PreloaderDialog;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

import dev.kryvanta.virexon.VirexonDiagnostics;
import dev.kryvanta.virexon.VirexonHardwareProbe;
import dev.kryvanta.virexon.display.ExternalDisplayHelper;
import dev.kryvanta.virexon.privilege.VirexonPrivilegeManager;
import dev.kryvanta.virexon.vm.QemuProcessRunner;
import dev.kryvanta.virexon.vm.VirexonVirtualizationProbe;
import dev.kryvanta.virexon.vm.VirtioDriverDownloader;
import dev.kryvanta.virexon.vm.VmPreflightValidator;
import dev.kryvanta.virexon.vm.VmUriPathResolver;
import dev.kryvanta.virexon.vm.WindowsVmConfig;
import dev.kryvanta.virexon.vm.WindowsVmManager;

/**
 * Pure-Dark Kryvanta Suite UI for managing Hybrid Root/Non-Root Windows 10/11 ARM64 VMs.
 */
public class MachinesFragment extends Fragment {

    private RecyclerView recyclerView;
    private View emptyStateView;
    private TextView tvDeviceModel;
    private TextView tvAccelBadge;
    private TextView tvHeroSpecBadge;
    private TextView tvHeroTitle;
    private TextView tvHeroSubtitle;
    private TextView tvStatRam;
    private TextView tvStatCpu;
    private TextView tvStatEngine;
    private View btCreateOrLaunch;
    private TextView tvCreateOrLaunchLabel;
    private TextView tvVirtDetails;
    private TextView tvPrivilegeStatus;
    private TextView tvExternalDisplay;
    private View llPrivilegeActions;
    private View btGrantShizuku;
    private View btDisablePhantom;
    private WindowsVmConfig primaryVm;
    private EditText activeIsoEditText;
    private DisplayManager.DisplayListener displayListener;

    private WindowsVmManager vmManager;
    private PreloaderDialog preloaderDialog;
    private VirexonVirtualizationProbe.ProbeResult latestProbe;
    private VirexonPrivilegeManager.PrivilegeSnapshot latestPriv;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private final ActivityResultLauncher<String[]> isoPickerLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null && activeIsoEditText != null && getContext() != null) {
                    String path = VmUriPathResolver.resolveLocalPath(getContext(), uri);
                    if (path != null && !path.isEmpty()) {
                        activeIsoEditText.setText(path);
                    } else {
                        Toast.makeText(getContext(), R.string.vm_iso_path_fallback_hint, Toast.LENGTH_LONG).show();
                    }
                }
            });

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHasOptionsMenu(true);
        preloaderDialog = new PreloaderDialog(getActivity());
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        ActionBar actionBar = ((AppCompatActivity) requireActivity()).getSupportActionBar();
        if (actionBar != null) {
            actionBar.setTitle(R.string.windows_arm_vm);
        }
        vmManager = new WindowsVmManager(requireContext());
        refreshHardwareProbe();
        loadVmList();
        Bundle args = getArguments();
        if (args != null && args.getBoolean("open_create", false)) {
            args.remove("open_create");
            showCreateOrEditDialog(null);
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View root = inflater.inflate(R.layout.suite_machines_fragment, container, false);
        tvDeviceModel = root.findViewById(R.id.TVVmDeviceModel);
        tvAccelBadge = root.findViewById(R.id.TVVmAccelBadge);
        tvHeroSpecBadge = root.findViewById(R.id.TVVmHeroSpecBadge);
        tvHeroTitle = root.findViewById(R.id.TVVmHeroTitle);
        tvHeroSubtitle = root.findViewById(R.id.TVVmHeroSubtitle);
        tvStatRam = root.findViewById(R.id.TVVmStatRam);
        tvStatCpu = root.findViewById(R.id.TVVmStatCpu);
        tvStatEngine = root.findViewById(R.id.TVVmStatEngine);
        btCreateOrLaunch = root.findViewById(R.id.BTCreateFirstVm);
        tvCreateOrLaunchLabel = root.findViewById(R.id.TVCreateFirstVmLabel);
        tvVirtDetails = root.findViewById(R.id.TVVmVirtDetails);
        tvPrivilegeStatus = root.findViewById(R.id.TVVmPrivilegeStatus);
        tvExternalDisplay = root.findViewById(R.id.TVVmExternalDisplay);
        llPrivilegeActions = root.findViewById(R.id.LLVmPrivilegeActions);
        btGrantShizuku = root.findViewById(R.id.BTVmGrantShizuku);
        btDisablePhantom = root.findViewById(R.id.BTVmDisablePhantom);
        recyclerView = root.findViewById(R.id.RVWindowsVms);
        emptyStateView = root.findViewById(R.id.LLVmEmptyState);
        recyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));

        if (tvStatRam != null) {
            ActivityManager am = (ActivityManager) requireContext().getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            if (am != null) {
                am.getMemoryInfo(mi);
                tvStatRam.setText(String.format(Locale.US, "%.1f GB", mi.totalMem / (1024.0 * 1024.0 * 1024.0)));
            }
        }
        View heroConfig = root.findViewById(R.id.BTVmHeroConfig);
        if (heroConfig != null) {
            heroConfig.setOnClickListener(v -> {
                if (getActivity() instanceof MainActivity) {
                    ((MainActivity) getActivity()).selectPrimaryTab(MainActivity.TAB_TOOLS_ID);
                }
            });
        }

        if (tvExternalDisplay != null) {
            tvExternalDisplay.setOnClickListener(v -> showExternalDisplayInfoDialog());
        }

        if (btGrantShizuku != null) {
            btGrantShizuku.setOnClickListener(v -> VirexonPrivilegeManager.requestShizukuPermission());
        }
        if (btDisablePhantom != null) {
            btDisablePhantom.setOnClickListener(v -> {
                v.setEnabled(false);
                runInBackground(() -> {
                    VirexonPrivilegeManager.PrivilegeSnapshot updated =
                            VirexonPrivilegeManager.disablePhantomProcessKiller();
                    Activity act = getActivity();
                    if (act == null || !isAdded()) return;
                    act.runOnUiThread(() -> {
                        v.setEnabled(true);
                        bindPrivilegeSnapshot(updated);
                        Toast.makeText(act, updated.phantomDetail, Toast.LENGTH_SHORT).show();
                    });
                });
            });
        }
        VirexonPrivilegeManager.setOnPrivilegeChangedListener(this::refreshHardwareProbe);

        if (btCreateOrLaunch != null) {
            btCreateOrLaunch.setOnClickListener(v -> {
                if (primaryVm != null) {
                    launchVm(primaryVm);
                } else {
                    showCreateOrEditDialog(null);
                }
            });
        }
        return root;
    }

    @Override
    public void onCreateOptionsMenu(@NonNull Menu menu, @NonNull MenuInflater inflater) {
        menu.clear();
        inflater.inflate(R.menu.windows_vm_menu, menu);
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == R.id.windows_vm_menu_add) {
            showCreateOrEditDialog(null);
            return true;
        }
        if (item.getItemId() == R.id.windows_vm_menu_diagnostics) {
            showDiagnosticsDialog();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    public void onStart() {
        super.onStart();
        Context ctx = getContext();
        if (ctx != null && displayListener == null) {
            displayListener = ExternalDisplayHelper.registerListener(ctx, () -> runOnActiveUiThread(this::refreshExternalDisplayStatus));
        }
        refreshExternalDisplayStatus();
    }

    @Override
    public void onStop() {
        Context ctx = getContext();
        if (ctx != null && displayListener != null) {
            ExternalDisplayHelper.unregisterListener(ctx, displayListener);
            displayListener = null;
        }
        super.onStop();
    }

    @Override
    public void onResume() {
        super.onResume();
        refreshHardwareProbe();
        refreshExternalDisplayStatus();
        loadVmList();
    }

    @Override
    public void onDestroyView() {
        VirexonPrivilegeManager.setOnPrivilegeChangedListener(null);
        activeIsoEditText = null;
        recyclerView = null;
        emptyStateView = null;
        tvDeviceModel = null;
        tvAccelBadge = null;
        tvHeroSpecBadge = null;
        tvHeroTitle = null;
        tvHeroSubtitle = null;
        tvStatRam = null;
        tvStatCpu = null;
        tvStatEngine = null;
        btCreateOrLaunch = null;
        tvCreateOrLaunchLabel = null;
        tvVirtDetails = null;
        tvPrivilegeStatus = null;
        tvExternalDisplay = null;
        llPrivilegeActions = null;
        btGrantShizuku = null;
        btDisablePhantom = null;
        super.onDestroyView();
    }

    @Override
    public void onDestroy() {
        VirexonPrivilegeManager.setOnPrivilegeChangedListener(null);
        executor.shutdownNow();
        super.onDestroy();
    }

    private void runInBackground(Runnable task) {
        if (!executor.isShutdown()) {
            try {
                executor.execute(task);
            } catch (RejectedExecutionException ignored) {
            }
        }
    }

    private void runOnActiveUiThread(Runnable action) {
        Activity activity = getActivity();
        if (activity == null || !isAdded() || getView() == null) return;
        activity.runOnUiThread(() -> {
            if (!isAdded() || getView() == null || activity.isFinishing() || activity.isDestroyed()) return;
            action.run();
        });
    }

    private void refreshHardwareProbe() {
        if (tvAccelBadge != null) {
            tvAccelBadge.setText(getString(R.string.loading));
        }
        runInBackground(() -> {
            VirexonVirtualizationProbe.ProbeResult probe = VirexonVirtualizationProbe.probe();
            VirexonPrivilegeManager.PrivilegeSnapshot priv = VirexonPrivilegeManager.probe();
            latestProbe = probe;
            latestPriv = priv;
            runOnActiveUiThread(() -> {
                bindProbeResult(probe);
                bindPrivilegeSnapshot(priv);
                loadVmList();
            });
        });
    }

    private void bindPrivilegeSnapshot(VirexonPrivilegeManager.PrivilegeSnapshot priv) {
        Context ctx = getContext();
        if (tvPrivilegeStatus != null) {
            tvPrivilegeStatus.setText(getString(R.string.vm_privilege_line, priv.tier.label, priv.phantomDetail));
            if (ctx != null) {
                int colorRes;
                if (priv.phantomDisabled) {
                    colorRes = R.color.suite_success;
                } else if (priv.tier != VirexonPrivilegeManager.Tier.NONE) {
                    colorRes = R.color.suite_warn;
                } else {
                    colorRes = R.color.suite_text_muted;
                }
                tvPrivilegeStatus.setTextColor(ctx.getColor(colorRes));
            }
        }
        boolean showGrant = priv.shizukuRunning && !priv.shizukuGranted;
        boolean showDisable = priv.tier != VirexonPrivilegeManager.Tier.NONE && !priv.phantomDisabled;
        if (btGrantShizuku != null) {
            btGrantShizuku.setVisibility(showGrant ? View.VISIBLE : View.GONE);
        }
        if (btDisablePhantom != null) {
            btDisablePhantom.setVisibility(showDisable ? View.VISIBLE : View.GONE);
        }
        if (llPrivilegeActions != null) {
            llPrivilegeActions.setVisibility((showGrant || showDisable) ? View.VISIBLE : View.GONE);
        }
    }

    private void bindProbeResult(VirexonVirtualizationProbe.ProbeResult probe) {
        if (tvDeviceModel != null) {
            tvDeviceModel.setText("QEMU AArch64 - " + probe.cpuCores + " CPU");
        }
        if (tvStatCpu != null) {
            tvStatCpu.setText(probe.cpuCores + " cores");
        }
        if (tvStatEngine != null) {
            tvStatEngine.setText(probe.recommendedMode.usesKvm ? "KVM" : "TCG");
        }
        Context ctx = getContext();
        if (tvAccelBadge != null && ctx != null) {
            tvAccelBadge.setText(probe.recommendedMode.displayLabel);
            tvAccelBadge.setBackgroundResource(probe.recommendedMode.usesKvm || probe.rootAvailable
                    ? R.drawable.suite_pill_ready
                    : R.drawable.suite_pill_neutral);
            tvAccelBadge.setTextColor(ctx.getColor(
                    probe.recommendedMode.usesKvm || probe.rootAvailable
                            ? R.color.suite_success
                            : R.color.suite_accent_bright));
        }
        if (tvVirtDetails != null) {
            String rootLabel = getString(probe.rootAvailable ? R.string.vm_root_yes : R.string.vm_root_no);
            int kvmRes = probe.kvmRootAccessible ? R.string.vm_kvm_ready
                    : (probe.gunyahExists ? R.string.vm_kvm_gunyah : R.string.vm_kvm_unavailable);
            tvVirtDetails.setText(rootLabel + " - " + getString(kvmRes));
        }
    }

    private void loadVmList() {
        if (vmManager == null || recyclerView == null) return;
        List<WindowsVmConfig> vms = vmManager.listVms();
        recyclerView.setAdapter(new VmAdapter(vms));
        recyclerView.setVisibility(vms.isEmpty() ? View.GONE : View.VISIBLE);
        if (emptyStateView != null) {
            emptyStateView.setVisibility(vms.isEmpty() ? View.VISIBLE : View.GONE);
        }
        primaryVm = vms.isEmpty() ? null : vms.get(0);
        if (tvHeroTitle != null) {
            tvHeroTitle.setText(primaryVm != null ? primaryVm.name : getString(R.string.windows_arm_vm));
        }
        if (tvHeroSubtitle != null) {
            tvHeroSubtitle.setText(primaryVm != null
                    ? (primaryVm.osPreset + " - " + (primaryVm.ramMb / 1024) + " GB - " + primaryVm.cpuCores + " CPUs")
                    : getString(R.string.vm_empty_title));
        }
        if (tvHeroSpecBadge != null) {
            tvHeroSpecBadge.setText(primaryVm != null ? (primaryVm.diskSizeGb + " GB qcow2") : "UEFI ARM64");
        }
        if (tvCreateOrLaunchLabel != null) {
            tvCreateOrLaunchLabel.setText(primaryVm != null ? R.string.run : R.string.vm_create_button);
        }
    }

    private void showCreateOrEditDialog(@Nullable WindowsVmConfig existing) {
        Context ctx = requireContext();
        View form = LayoutInflater.from(ctx).inflate(R.layout.windows_vm_create_dialog, null);
        EditText etName = form.findViewById(R.id.ETVmName);
        Spinner sOs = form.findViewById(R.id.SVmOsPreset);
        Spinner sAccel = form.findViewById(R.id.SVmAccelMode);
        Spinner sRam = form.findViewById(R.id.SVmRam);
        Spinner sCpu = form.findViewById(R.id.SVmCpu);
        Spinner sDiskGb = form.findViewById(R.id.SVmDiskGb);
        EditText etIso = form.findViewById(R.id.ETVmIsoPath);
        View btBrowseIso = form.findViewById(R.id.BTBrowseVmIso);
        EditText etSecondaryIso = form.findViewById(R.id.ETVmSecondaryIsoPath);
        View btBrowseSecondaryIso = form.findViewById(R.id.BTBrowseVmSecondaryIso);
        View btClearSecondaryIso = form.findViewById(R.id.BTClearVmSecondaryIso);
        EditText etDiskOverride = form.findViewById(R.id.ETVmDiskPathOverride);
        EditText etSharedFolder = form.findViewById(R.id.ETVmSharedFolder);
        EditText etExtraQemuArgs = form.findViewById(R.id.ETVmExtraQemuArgs);
        CheckBox cbNet = form.findViewById(R.id.CBVmEnableNetwork);
        CheckBox cbAudio = form.findViewById(R.id.CBVmEnableAudio);
        CheckBox cbVirtioGpu = form.findViewById(R.id.CBVmEnableVirtioGpu);
        CheckBox cbAutoBypass = form.findViewById(R.id.CBVmAutoBypassWin11);

        String[] osItems = {
                WindowsVmConfig.PRESET_WIN11_ARM64,
                WindowsVmConfig.PRESET_WIN10_ARM64,
                WindowsVmConfig.PRESET_UEFI_SHELL
        };
        sOs.setAdapter(new ArrayAdapter<>(ctx, android.R.layout.simple_spinner_dropdown_item, osItems));

        String[] accelLabels = {
                getString(R.string.vm_accel_auto),
                getString(R.string.vm_accel_kvm_root),
                getString(R.string.vm_accel_tcg_root),
                getString(R.string.vm_accel_tcg_non_root)
        };
        VirexonVirtualizationProbe.AccelPreference[] accelValues = {
                VirexonVirtualizationProbe.AccelPreference.AUTO,
                VirexonVirtualizationProbe.AccelPreference.KVM_ROOT,
                VirexonVirtualizationProbe.AccelPreference.TCG_ROOT_BOOST,
                VirexonVirtualizationProbe.AccelPreference.TCG_NON_ROOT
        };
        sAccel.setAdapter(new ArrayAdapter<>(ctx, android.R.layout.simple_spinner_dropdown_item, accelLabels));

        Integer[] ramValues = {2048, 3072, 4096, 6144};
        String[] ramLabels = {"2048 MB (2 GB)", "3072 MB (3 GB)", "4096 MB (4 GB)", "6144 MB (6 GB)"};
        sRam.setAdapter(new ArrayAdapter<>(ctx, android.R.layout.simple_spinner_dropdown_item, ramLabels));

        Integer[] cpuValues = {2, 4, 6, 8};
        String[] cpuLabels = {"2 CPU", "4 CPU", "6 CPU", "8 CPU"};
        sCpu.setAdapter(new ArrayAdapter<>(ctx, android.R.layout.simple_spinner_dropdown_item, cpuLabels));

        Integer[] diskValues = {32, 64, 80, 128};
        String[] diskLabels = {
                "32 GB (qcow2 - Win10)",
                "64 GB (qcow2 - Win11)",
                "80 GB (qcow2)",
                "128 GB (qcow2)"
        };
        sDiskGb.setAdapter(new ArrayAdapter<>(ctx, android.R.layout.simple_spinner_dropdown_item, diskLabels));

        final boolean canResize = existing != null
                && existing.diskPath != null
                && existing.diskPath.toLowerCase(java.util.Locale.US).endsWith(".qcow2");

        if (existing != null) {
            etName.setText(existing.name);
            etIso.setText(existing.isoPath);
            if (etSecondaryIso != null) {
                etSecondaryIso.setText(existing.secondaryIsoPath);
            }
            etDiskOverride.setText(existing.diskPath);
            if (etSharedFolder != null) {
                etSharedFolder.setText(existing.sharedFolderPath);
            }
            if (etExtraQemuArgs != null) {
                etExtraQemuArgs.setText(existing.extraQemuArgs);
            }
            cbNet.setChecked(existing.enableNetwork);
            if (cbAudio != null) {
                cbAudio.setChecked(existing.enableAudio);
            }
            if (cbVirtioGpu != null) {
                cbVirtioGpu.setChecked(existing.enableVirtioGpu);
            }
            if (cbAutoBypass != null) {
                cbAutoBypass.setChecked(existing.autoBypassWin11Checks);
            }
            sDiskGb.setEnabled(canResize);
            for (int i = 0; i < osItems.length; i++) {
                if (osItems[i].equals(existing.osPreset)) sOs.setSelection(i);
            }
            for (int i = 0; i < accelValues.length; i++) {
                if (accelValues[i] == existing.accelPreference) sAccel.setSelection(i);
            }
            for (int i = 0; i < ramValues.length; i++) {
                if (ramValues[i] == existing.ramMb) sRam.setSelection(i);
            }
            for (int i = 0; i < cpuValues.length; i++) {
                if (cpuValues[i] == existing.cpuCores) sCpu.setSelection(i);
            }
            int diskSel = existing.diskSizeGb > 128 ? diskValues.length - 1 : 0;
            for (int i = 0; i < diskValues.length; i++) {
                if (diskValues[i] == existing.diskSizeGb) {
                    diskSel = i;
                    break;
                }
            }
            sDiskGb.setSelection(diskSel);
        } else {
            etName.setText("Win11-ARM-1");
            sRam.setSelection(2);
            sCpu.setSelection(1);
            sDiskGb.setSelection(1);
            if (cbAutoBypass != null) {
                cbAutoBypass.setChecked(true);
            }
        }

        btBrowseIso.setOnClickListener(v -> {
            activeIsoEditText = etIso;
            isoPickerLauncher.launch(new String[]{"*/*"});
        });
        if (btBrowseSecondaryIso != null && etSecondaryIso != null) {
            btBrowseSecondaryIso.setOnClickListener(v -> {
                activeIsoEditText = etSecondaryIso;
                isoPickerLauncher.launch(new String[]{"*/*"});
            });
        }
        if (btClearSecondaryIso != null && etSecondaryIso != null) {
            btClearSecondaryIso.setOnClickListener(v -> etSecondaryIso.setText(""));
        }

        AlertDialog dialog = new AlertDialog.Builder(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(existing == null ? R.string.vm_create_button : R.string.edit)
                .setView(form)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.save, null)
                .create();

        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(btn -> {
            String name = etName.getText().toString().trim();
            String osPreset = osItems[sOs.getSelectedItemPosition()];
            VirexonVirtualizationProbe.AccelPreference accelPref = accelValues[sAccel.getSelectedItemPosition()];
            int ramMb = ramValues[sRam.getSelectedItemPosition()];
            int cpus = cpuValues[sCpu.getSelectedItemPosition()];
            int diskGb = diskValues[sDiskGb.getSelectedItemPosition()];
            String isoPath = etIso.getText().toString().trim();
            String secondaryIsoPath = etSecondaryIso != null ? etSecondaryIso.getText().toString().trim() : "";
            String diskOverride = etDiskOverride.getText().toString().trim();
            String sharedFolder = etSharedFolder != null ? etSharedFolder.getText().toString().trim() : "";
            String extraArgs = etExtraQemuArgs != null ? etExtraQemuArgs.getText().toString().trim() : "";
            boolean net = cbNet.isChecked();
            boolean audio = cbAudio == null || cbAudio.isChecked();
            boolean virtioGpu = cbVirtioGpu != null && cbVirtioGpu.isChecked();
            boolean autoBypass = cbAutoBypass == null || cbAutoBypass.isChecked();

            VirexonHardwareProbe.HardwareSummary hw = VirexonHardwareProbe.read(ctx);
            List<String> warnings = VmPreflightValidator.validate(
                    isoPath, ramMb, hw.totalRamBytes, ctx.getFilesDir().getUsableSpace());

            Runnable commitSave = () -> {
                dialog.dismiss();
                if (existing == null) {
                    preloaderDialog.showOnUiThread(R.string.vm_preparing_runtime);
                    runInBackground(() -> {
                        try {
                            WindowsVmConfig created = vmManager.createVm(
                                    name, osPreset, ramMb, cpus, diskGb,
                                    isoPath, secondaryIsoPath, accelPref, net,
                                    null
                            );
                            created.autoBypassWin11Checks = autoBypass;
                            created.enableAudio = audio;
                            created.enableVirtioGpu = virtioGpu;
                            created.sharedFolderPath = sharedFolder;
                            created.extraQemuArgs = extraArgs;
                            if (!diskOverride.isEmpty()) {
                                created.diskPath = diskOverride;
                            }
                            vmManager.saveVm(created);
                            Activity act = getActivity();
                            if (act != null) {
                                act.runOnUiThread(() -> {
                                    preloaderDialog.closeOnUiThread();
                                    loadVmList();
                                });
                            }
                        } catch (Exception e) {
                            Activity act = getActivity();
                            if (act != null) {
                                act.runOnUiThread(() -> {
                                    preloaderDialog.closeOnUiThread();
                                    Toast.makeText(act, "VM Error: " + e.getMessage(), Toast.LENGTH_LONG).show();
                                });
                            }
                        }
                    });
                } else {
                    existing.name = name.isEmpty() ? existing.name : name;
                    existing.osPreset = osPreset;
                    existing.accelPreference = accelPref;
                    existing.ramMb = ramMb;
                    existing.cpuCores = cpus;
                    existing.isoPath = isoPath;
                    existing.secondaryIsoPath = secondaryIsoPath;
                    if (!diskOverride.isEmpty()) {
                        existing.diskPath = diskOverride;
                    }
                    existing.sharedFolderPath = sharedFolder;
                    existing.extraQemuArgs = extraArgs;
                    existing.enableNetwork = net;
                    existing.enableAudio = audio;
                    existing.enableVirtioGpu = virtioGpu;
                    existing.autoBypassWin11Checks = autoBypass;
                    final int requestedDiskGb = diskGb;
                    final boolean shouldResize = canResize && requestedDiskGb > existing.diskSizeGb;
                    final boolean triedShrink = canResize && requestedDiskGb < existing.diskSizeGb;
                    runInBackground(() -> {
                        try {
                            if (shouldResize) {
                                vmManager.resizeQcow2Disk(existing, requestedDiskGb);
                            }
                            vmManager.saveVm(existing);
                            Activity act = getActivity();
                            if (act != null) {
                                act.runOnUiThread(() -> {
                                    if (triedShrink) {
                                        Toast.makeText(act, "Disk size can only be expanded, not shrunk", Toast.LENGTH_SHORT).show();
                                    }
                                    loadVmList();
                                });
                            }
                        } catch (Exception e) {
                            Activity act = getActivity();
                            if (act != null) {
                                act.runOnUiThread(() -> Toast.makeText(act, "Save failed: " + e.getMessage(), Toast.LENGTH_LONG).show());
                            }
                        }
                    });
                }
            };

            if (!warnings.isEmpty()) {
                StringBuilder msg = new StringBuilder();
                for (String w : warnings) {
                    msg.append("- ").append(w).append("\n\n");
                }
                new AlertDialog.Builder(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle(R.string.vm_preflight_warn_title)
                        .setMessage(msg.toString().trim())
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.vm_preflight_continue, (d2, w2) -> commitSave.run())
                        .show();
            } else {
                commitSave.run();
            }
        }));
        dialog.show();
    }

    private void refreshExternalDisplayStatus() {
        Context ctx = getContext();
        if (tvExternalDisplay == null || ctx == null) return;
        Display ext = ExternalDisplayHelper.findAnyExternalDisplay(ctx);
        if (ext != null) {
            Display.Mode mode = ext.getMode();
            String res = mode != null ? (mode.getPhysicalWidth() + "x" + mode.getPhysicalHeight()) : ext.getName();
            tvExternalDisplay.setText(getString(R.string.vm_external_status_connected, res));
            tvExternalDisplay.setBackgroundResource(R.drawable.suite_pill_ready);
            tvExternalDisplay.setTextColor(ctx.getColor(R.color.suite_success));
        } else {
            tvExternalDisplay.setText(R.string.vm_external_status_disconnected);
            tvExternalDisplay.setBackgroundResource(R.drawable.suite_pill_neutral);
            tvExternalDisplay.setTextColor(ctx.getColor(R.color.suite_text_muted));
        }
    }

    private void showExternalDisplayInfoDialog() {
        Context ctx = requireContext();
        Display ext = ExternalDisplayHelper.findAnyExternalDisplay(ctx);
        String title = ext != null ? ExternalDisplayHelper.describeDisplay(ext) : getString(R.string.vm_external_none_title);
        String msg = ext != null
                ? getString(R.string.vm_external_ready_hint)
                : getString(R.string.vm_external_none_hint);
        new AlertDialog.Builder(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title)
                .setMessage(msg)
                .setPositiveButton(R.string.ok, null)
                .show();
    }

    private void launchVm(WindowsVmConfig vm) {
        launchVmInternal(vm, null);
    }

    private void launchVmInternal(WindowsVmConfig vm, @Nullable Display externalDisplay) {
        boolean hasIso = vm.isoPath != null && !vm.isoPath.trim().isEmpty();
        File disk = vm.diskPath != null && !vm.diskPath.isEmpty() ? new File(vm.diskPath) : null;
        boolean hasPopulatedDisk = disk != null && disk.isFile() && disk.length() >= (2L * 1024L * 1024L);
        if (!hasIso && !hasPopulatedDisk && !WindowsVmConfig.PRESET_UEFI_SHELL.equals(vm.osPreset)) {
            Toast.makeText(requireContext(), R.string.vm_missing_iso_hint, Toast.LENGTH_LONG).show();
        }
        Intent intent = new Intent(requireContext(), VirexonVmDisplayActivity.class);
        intent.putExtra(VirexonVmDisplayActivity.EXTRA_VM_ID, vm.id);
        if (externalDisplay != null) {
            Context ctx = requireContext();
            ExternalDisplayHelper.launchActivityOnDisplayWithFallback(ctx, intent, externalDisplay.getDisplayId(), () -> {
                Toast.makeText(ctx, getString(R.string.vm_external_failed, "Fallback to local display"), Toast.LENGTH_LONG).show();
                startActivity(intent);
            });
        } else {
            startActivity(intent);
        }
    }

    private void showVmMenu(View anchor, WindowsVmConfig vm) {
        PopupMenu popup = new PopupMenu(requireContext(), anchor);
        final Display extDisplay = ExternalDisplayHelper.findAnyExternalDisplay(requireContext());
        if (extDisplay != null) {
            popup.getMenu().add(0, 9, 0, getString(R.string.launch_on_external_display));
        }
        popup.getMenu().add(0, 1, 1, getString(R.string.edit));
        popup.getMenu().add(0, 4, 2, getString(R.string.vm_snapshots));
        if (vm.diskPath != null && vm.diskPath.toLowerCase(java.util.Locale.US).endsWith(".qcow2")) {
            popup.getMenu().add(0, 5, 3, getString(R.string.vm_compact_disk));
        }
        popup.getMenu().add(0, 7, 4, getString(R.string.vm_clone));
        popup.getMenu().add(0, 8, 5, getString(R.string.vm_download_virtio));
        popup.getMenu().add(0, 2, 6, getString(R.string.vm_view_qemu_log));
        popup.getMenu().add(0, 6, 7, getString(R.string.vm_diagnostics));
        popup.getMenu().add(0, 3, 8, getString(R.string.remove));
        popup.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 9:
                    launchVmInternal(vm, extDisplay);
                    return true;
                case 1:
                    showCreateOrEditDialog(vm);
                    return true;
                case 4:
                    showSnapshotsDialog(vm);
                    return true;
                case 5:
                    compactVmDisk(vm);
                    return true;
                case 7:
                    cloneVm(vm);
                    return true;
                case 8:
                    downloadAndAttachVirtioIso(vm);
                    return true;
                case 2:
                    showVmLog(vm);
                    return true;
                case 6:
                    showDiagnosticsDialog();
                    return true;
                case 3:
                    new AlertDialog.Builder(requireContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle(R.string.remove)
                            .setMessage(getString(R.string.vm_delete_confirm_msg, vm.name))
                            .setNegativeButton(R.string.cancel, null)
                            .setPositiveButton(R.string.remove, (d, w) -> {
                                vmManager.deleteVm(vm.id);
                                loadVmList();
                            })
                            .show();
                    return true;
                default:
                    return false;
            }
        });
        popup.show();
    }

    private void downloadAndAttachVirtioIso(WindowsVmConfig vm) {
        Context ctx = requireContext();
        AtomicBoolean cancelled = new AtomicBoolean(false);
        android.widget.ProgressBar bar = new android.widget.ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal);
        bar.setIndeterminate(true);
        bar.setPadding(36, 28, 36, 12);
        TextView status = new TextView(ctx);
        status.setPadding(36, 8, 36, 16);
        status.setText(R.string.loading);
        android.widget.LinearLayout box = new android.widget.LinearLayout(ctx);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.addView(bar);
        box.addView(status);

        AlertDialog dlg = new AlertDialog.Builder(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(R.string.vm_download_virtio)
                .setView(box)
                .setNegativeButton(R.string.cancel, (d, w) -> cancelled.set(true))
                .setCancelable(false)
                .create();
        dlg.show();

        Thread dlThread = new Thread(() -> {
            try {
                File iso = VirtioDriverDownloader.downloadIfNeeded(ctx.getApplicationContext(), cancelled, (dl, total) -> {
                    Activity act = getActivity();
                    if (act == null || !isAdded()) return;
                    act.runOnUiThread(() -> {
                        if (!isAdded()) return;
                        if (total > 0L) {
                            bar.setIndeterminate(false);
                            bar.setMax(100);
                            bar.setProgress((int) Math.min(100L, (dl * 100L) / total));
                            status.setText(String.format(Locale.US, "%.1f / %.1f MB",
                                    dl / (1024.0 * 1024.0), total / (1024.0 * 1024.0)));
                        } else {
                            status.setText(String.format(Locale.US, "%.1f MB", dl / (1024.0 * 1024.0)));
                        }
                    });
                });
                vm.secondaryIsoPath = iso.getAbsolutePath();
                vmManager.saveVm(vm);
                Activity act = getActivity();
                if (act != null && isAdded()) {
                    act.runOnUiThread(() -> {
                        if (dlg.isShowing() && !act.isFinishing() && !act.isDestroyed()) {
                            dlg.dismiss();
                        }
                        if (isAdded()) {
                            Toast.makeText(act, getString(R.string.vm_virtio_attached, iso.getName()), Toast.LENGTH_LONG).show();
                            loadVmList();
                        }
                    });
                }
            } catch (Exception e) {
                Activity act = getActivity();
                if (act != null && isAdded()) {
                    act.runOnUiThread(() -> {
                        if (dlg.isShowing() && !act.isFinishing() && !act.isDestroyed()) {
                            dlg.dismiss();
                        }
                        if (isAdded()) {
                            Toast.makeText(act, "VirtIO: " + e.getMessage(), Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        }, "VirexonVirtioDownload");
        dlThread.setDaemon(true);
        dlThread.start();
    }

    private void cloneVm(WindowsVmConfig vm) {
        preloaderDialog.showOnUiThread(R.string.loading);
        runInBackground(() -> {
            try {
                WindowsVmConfig cloned = vmManager.cloneVm(vm, vm.name + " (Copy)");
                Activity act = getActivity();
                if (act != null && isAdded()) {
                    act.runOnUiThread(() -> {
                        preloaderDialog.closeOnUiThread();
                        Toast.makeText(act, getString(R.string.vm_cloned_toast, cloned.name), Toast.LENGTH_SHORT).show();
                        loadVmList();
                    });
                }
            } catch (Exception e) {
                Activity act = getActivity();
                if (act != null && isAdded()) {
                    act.runOnUiThread(() -> {
                        preloaderDialog.closeOnUiThread();
                        Toast.makeText(act, "Clone error: " + e.getMessage(), Toast.LENGTH_LONG).show();
                    });
                }
            }
        });
    }

    private void compactVmDisk(WindowsVmConfig vm) {
        preloaderDialog.showOnUiThread(R.string.loading);
        runInBackground(() -> {
            try {
                long freedBytes = vmManager.compactQcow2Disk(vm);
                double freedMb = freedBytes / (1024.0 * 1024.0);
                Activity act = getActivity();
                if (act != null && isAdded()) {
                    act.runOnUiThread(() -> {
                        preloaderDialog.closeOnUiThread();
                        Toast.makeText(act, getString(R.string.vm_compacted_toast, freedMb), Toast.LENGTH_LONG).show();
                        loadVmList();
                    });
                }
            } catch (Exception e) {
                Activity act = getActivity();
                if (act != null && isAdded()) {
                    act.runOnUiThread(() -> {
                        preloaderDialog.closeOnUiThread();
                        Toast.makeText(act, "Compact error: " + e.getMessage(), Toast.LENGTH_LONG).show();
                    });
                }
            }
        });
    }

    private void showDiagnosticsDialog() {
        Context ctx = requireContext();
        String report = VirexonDiagnostics.buildReport(
                ctx,
                latestProbe,
                latestPriv,
                vmManager != null ? vmManager.listVms() : null
        );
        TextView tv = new TextView(ctx);
        tv.setText(report);
        tv.setTextSize(11f);
        tv.setPadding(24, 18, 24, 18);
        ScrollView sv = new ScrollView(ctx);
        sv.addView(tv);
        new AlertDialog.Builder(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(R.string.vm_diagnostics)
                .setView(sv)
                .setNegativeButton(R.string.ok, null)
                .setPositiveButton(R.string.copy, (d, w) -> {
                    ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("Virexon Diagnostics", report));
                        int nl = report.indexOf('\n');
                        String firstLine = (nl >= 0 ? report.substring(0, nl) : report).trim();
                        Toast.makeText(ctx, firstLine.isEmpty() ? getString(R.string.copy) : firstLine, Toast.LENGTH_SHORT).show();
                    }
                })
                .show();
    }

    private void showSnapshotsDialog(WindowsVmConfig vm) {
        Context ctx = requireContext();
        preloaderDialog.showOnUiThread(R.string.loading);
        runInBackground(() -> {
            List<WindowsVmManager.VmSnapshot> snapshots;
            String errMsg = null;
            try {
                snapshots = vmManager.listSnapshots(vm);
            } catch (Exception e) {
                snapshots = new ArrayList<>();
                errMsg = e.getMessage();
            }
            final List<WindowsVmManager.VmSnapshot> loaded = snapshots;
            final String finalErr = errMsg;
            Activity act = getActivity();
            if (act == null || !isAdded()) return;
            act.runOnUiThread(() -> {
                preloaderDialog.closeOnUiThread();
                if (finalErr != null) {
                    Toast.makeText(act, finalErr, Toast.LENGTH_LONG).show();
                    return;
                }
                String[] labels = new String[loaded.size()];
                for (int i = 0; i < loaded.size(); i++) {
                    WindowsVmManager.VmSnapshot s = loaded.get(i);
                    labels[i] = s.tag + " (" + s.vmSize + " - " + s.date + ")";
                }
                AlertDialog.Builder b = new AlertDialog.Builder(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle(vm.name + " - " + getString(R.string.vm_snapshots))
                        .setPositiveButton(R.string.vm_snapshot_create, (d, w) -> promptCreateSnapshot(vm))
                        .setNegativeButton(R.string.cancel, null);
                if (labels.length == 0) {
                    b.setMessage(R.string.vm_snapshots_empty);
                } else {
                    b.setItems(labels, (d, which) -> showSnapshotActionsDialog(vm, loaded.get(which)));
                }
                b.show();
            });
        });
    }

    private void promptCreateSnapshot(WindowsVmConfig vm) {
        Context ctx = requireContext();
        EditText input = new EditText(ctx);
        input.setHint("clean-install");
        input.setTextColor(getResources().getColor(R.color.suite_text_primary, null));
        new AlertDialog.Builder(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(R.string.vm_snapshot_create)
                .setView(input)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.save, (d, w) -> {
                    String raw = input.getText().toString();
                    preloaderDialog.showOnUiThread(R.string.loading);
                    runInBackground(() -> {
                        try {
                            String created = vmManager.createSnapshot(vm, raw);
                            Activity act = getActivity();
                            if (act != null) {
                                act.runOnUiThread(() -> {
                                    preloaderDialog.closeOnUiThread();
                                    Toast.makeText(act, getString(R.string.vm_snapshot_created, created), Toast.LENGTH_SHORT).show();
                                });
                            }
                        } catch (Exception e) {
                            Activity act = getActivity();
                            if (act != null) {
                                act.runOnUiThread(() -> {
                                    preloaderDialog.closeOnUiThread();
                                    Toast.makeText(act, "Snapshot error: " + e.getMessage(), Toast.LENGTH_LONG).show();
                                });
                            }
                        }
                    });
                })
                .show();
    }

    private void showSnapshotActionsDialog(WindowsVmConfig vm, WindowsVmManager.VmSnapshot snap) {
        Context ctx = requireContext();
        String[] actions = {
                getString(R.string.vm_snapshot_restore),
                getString(R.string.vm_snapshot_delete)
        };
        new AlertDialog.Builder(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(snap.tag)
                .setItems(actions, (d, idx) -> {
                    preloaderDialog.showOnUiThread(R.string.loading);
                    runInBackground(() -> {
                        try {
                            if (idx == 0) {
                                vmManager.restoreSnapshot(vm, snap.tag);
                            } else {
                                vmManager.deleteSnapshot(vm, snap.tag);
                            }
                            Activity act = getActivity();
                            if (act != null) {
                                act.runOnUiThread(() -> {
                                    preloaderDialog.closeOnUiThread();
                                    Toast.makeText(act, snap.tag + ": OK", Toast.LENGTH_SHORT).show();
                                });
                            }
                        } catch (Exception e) {
                            Activity act = getActivity();
                            if (act != null) {
                                act.runOnUiThread(() -> {
                                    preloaderDialog.closeOnUiThread();
                                    Toast.makeText(act, "Snapshot error: " + e.getMessage(), Toast.LENGTH_LONG).show();
                                });
                            }
                        }
                    });
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void showVmLog(WindowsVmConfig vm) {
        File logFile = new File(vmManager.getVmDir(vm.id), "qemu.log");
        String text = QemuProcessRunner.readLogTail(logFile, 6000);
        if (text.isEmpty()) text = getString(R.string.no_items_to_display_logs);
        TextView tv = new TextView(requireContext());
        tv.setText(text);
        tv.setTextSize(11f);
        tv.setPadding(24, 18, 24, 18);
        ScrollView sv = new ScrollView(requireContext());
        sv.addView(tv);
        new AlertDialog.Builder(requireContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(vm.name + " - QEMU Log")
                .setView(sv)
                .setPositiveButton(R.string.ok, null)
                .show();
    }

    private final class VmAdapter extends RecyclerView.Adapter<VmAdapter.Holder> {
        private final List<WindowsVmConfig> items;

        VmAdapter(List<WindowsVmConfig> items) {
            this.items = new ArrayList<>(items);
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.windows_vm_list_item, parent, false);
            return new Holder(v);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position) {
            WindowsVmConfig vm = items.get(position);
            h.tvName.setText(vm.name);
            VirexonVirtualizationProbe.AccelMode resolved = VirexonVirtualizationProbe.resolveMode(latestProbe, vm.accelPreference);
            String isoTag = (vm.isoPath != null && !vm.isoPath.isEmpty())
                    ? new File(vm.isoPath).getName()
                    : "UEFI / qcow2 " + vm.diskSizeGb + "GB";
            h.tvSubtitle.setText(vm.osPreset + " - " + vm.ramMb + " MB - " + vm.cpuCores + " CPU - "
                    + resolved.displayLabel + " - " + isoTag);
            if (h.tvBadges != null) {
                File d = (vm.diskPath != null && !vm.diskPath.isEmpty()) ? new File(vm.diskPath) : null;
                String diskUsed = (d != null && d.isFile())
                        ? String.format(Locale.US, "%.1f/%d GB", d.length() / (1024.0 * 1024.0 * 1024.0), vm.diskSizeGb)
                        : (vm.diskSizeGb + " GB");
                StringBuilder b = new StringBuilder(diskUsed);
                if (vm.enableAudio) b.append(" - Audio");
                if (vm.enableVirtioGpu) b.append(" - VirtIO-GPU");
                if (vm.enableNetwork) b.append(" - WebDAV");
                if (vm.secondaryIsoPath != null && !vm.secondaryIsoPath.trim().isEmpty()) {
                    b.append(" - CD1: ").append(new File(vm.secondaryIsoPath.trim()).getName());
                }
                h.tvBadges.setText(b.toString());
            }
            h.btRun.setOnClickListener(v -> launchVm(vm));
            h.btMenu.setOnClickListener(v -> showVmMenu(v, vm));
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        final class Holder extends RecyclerView.ViewHolder {
            final TextView tvName;
            final TextView tvSubtitle;
            final TextView tvBadges;
            final View btRun;
            final View btMenu;

            Holder(View v) {
                super(v);
                tvName = v.findViewById(R.id.TVVmName);
                tvSubtitle = v.findViewById(R.id.TVVmSubtitle);
                tvBadges = v.findViewById(R.id.TVVmBadges);
                btRun = v.findViewById(R.id.BTRunVm);
                btMenu = v.findViewById(R.id.BTMenuVm);
            }
        }
    }
}
