// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.ui;

import com.winlator.cmod.AdrenotoolsFragment;
import com.winlator.cmod.Box86_64RCFragment;
import com.winlator.cmod.BuildConfig;
import com.winlator.cmod.ContentsFragment;
import com.winlator.cmod.InputControlsFragment;
import com.winlator.cmod.MainActivity;
import com.winlator.cmod.R;
import com.winlator.cmod.SavesFragment;
import com.winlator.cmod.SettingsFragment;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.view.Display;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.Fragment;

import com.winlator.cmod.contentdialog.ControllerAssignmentDialog;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

import dev.kryvanta.virexon.VirexonDiagnostics;
import dev.kryvanta.virexon.VirexonHardwareProbe;
import dev.kryvanta.virexon.display.ExternalDisplayHelper;
import dev.kryvanta.virexon.privilege.VirexonPrivilegeManager;
import dev.kryvanta.virexon.vm.VirexonVirtualizationProbe;
import dev.kryvanta.virexon.vm.WindowsVmManager;

/**
 * Pure-Dark Kryvanta Suite Config and Tools Hub replacing the legacy navigation drawer.
 */
public class ConfigFragment extends Fragment {

    private TextView tvDeviceSummary;
    private TextView tvVersion;
    private TextView tvPrivilegeSummary;
    private TextView tvDisplaySummary;
    private DisplayManager.DisplayListener displayListener;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private volatile VirexonVirtualizationProbe.ProbeResult latestProbe;
    private volatile VirexonPrivilegeManager.PrivilegeSnapshot latestPriv;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHasOptionsMenu(false);
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View root = inflater.inflate(R.layout.suite_config_fragment, container, false);
        tvDeviceSummary = root.findViewById(R.id.TVToolsDeviceSummary);
        tvVersion = root.findViewById(R.id.TVToolsVersion);
        tvPrivilegeSummary = root.findViewById(R.id.TVToolsPrivilegeSummary);
        tvDisplaySummary = root.findViewById(R.id.TVToolsDisplaySummary);

        if (tvVersion != null) {
            tvVersion.setText("v" + BuildConfig.VERSION_NAME);
        }
        Context ctx = requireContext();
        VirexonHardwareProbe.HardwareSummary hw = VirexonHardwareProbe.read(ctx);
        if (tvDeviceSummary != null) {
            tvDeviceSummary.setText(hw.deviceModel + " - " + hw.gpuStatus + " - " + hw.androidVersion);
        }

        root.findViewById(R.id.RowToolsSettings).setOnClickListener(v -> openSub(new SettingsFragment()));
        root.findViewById(R.id.RowToolsInputControls).setOnClickListener(v -> openSub(new InputControlsFragment(0)));
        root.findViewById(R.id.RowToolsControllers).setOnClickListener(v -> ControllerAssignmentDialog.show(requireContext()));
        root.findViewById(R.id.RowToolsDrivers).setOnClickListener(v -> openSub(new AdrenotoolsFragment()));
        root.findViewById(R.id.RowToolsContents).setOnClickListener(v -> openSub(new ContentsFragment()));
        root.findViewById(R.id.RowToolsBoxRc).setOnClickListener(v -> openSub(new Box86_64RCFragment()));
        root.findViewById(R.id.RowToolsSaves).setOnClickListener(v -> openSub(new SavesFragment()));
        root.findViewById(R.id.RowToolsDiagnostics).setOnClickListener(v -> showDiagnostics());
        root.findViewById(R.id.RowToolsAbout).setOnClickListener(v -> {
            if (getActivity() instanceof MainActivity) {
                ((MainActivity) getActivity()).showAboutDialog();
            }
        });
        return root;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        ActionBar actionBar = ((AppCompatActivity) requireActivity()).getSupportActionBar();
        if (actionBar != null) {
            actionBar.setTitle(R.string.nav_tab_tools);
        }
        refreshStatusAsync();
    }

    @Override
    public void onStart() {
        super.onStart();
        Context ctx = getContext();
        if (ctx != null && displayListener == null) {
            displayListener = ExternalDisplayHelper.registerListener(ctx, () -> {
                Activity act = getActivity();
                if (act != null && isAdded()) {
                    act.runOnUiThread(this::refreshDisplaySummary);
                }
            });
        }
        refreshDisplaySummary();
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
        refreshStatusAsync();
        refreshDisplaySummary();
    }

    @Override
    public void onDestroyView() {
        tvDeviceSummary = null;
        tvVersion = null;
        tvPrivilegeSummary = null;
        tvDisplaySummary = null;
        super.onDestroyView();
    }

    @Override
    public void onDestroy() {
        executor.shutdownNow();
        super.onDestroy();
    }

    private void openSub(Fragment fragment) {
        if (getActivity() instanceof MainActivity) {
            ((MainActivity) getActivity()).openSubFragment(fragment);
        }
    }

    private void refreshDisplaySummary() {
        Context ctx = getContext();
        if (tvDisplaySummary == null || ctx == null) return;
        Display ext = ExternalDisplayHelper.findAnyExternalDisplay(ctx);
        if (ext != null) {
            Display.Mode mode = ext.getMode();
            String res = mode != null ? (mode.getPhysicalWidth() + "x" + mode.getPhysicalHeight()) : ext.getName();
            tvDisplaySummary.setText(getString(R.string.vm_external_status_connected, res));
            tvDisplaySummary.setBackgroundResource(R.drawable.suite_pill_ready);
            tvDisplaySummary.setTextColor(ctx.getColor(R.color.suite_success));
        } else {
            tvDisplaySummary.setText(R.string.vm_external_status_disconnected);
            tvDisplaySummary.setBackgroundResource(R.drawable.suite_pill_neutral);
            tvDisplaySummary.setTextColor(ctx.getColor(R.color.suite_text_muted));
        }
    }

    private void refreshStatusAsync() {
        if (executor.isShutdown()) return;
        try {
            executor.execute(() -> {
                VirexonVirtualizationProbe.ProbeResult probe = VirexonVirtualizationProbe.probe();
                VirexonPrivilegeManager.PrivilegeSnapshot priv = VirexonPrivilegeManager.probe();
                latestProbe = probe;
                latestPriv = priv;
                Activity act = getActivity();
                if (act == null || !isAdded()) return;
                act.runOnUiThread(() -> {
                    if (!isAdded() || tvPrivilegeSummary == null) return;
                    tvPrivilegeSummary.setText(getString(R.string.vm_privilege_line, priv.tier.label, priv.phantomDetail));
                    tvPrivilegeSummary.setTextColor(act.getColor(
                            priv.phantomDisabled ? R.color.suite_success : R.color.suite_text_muted));
                });
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    private void showDiagnostics() {
        Context ctx = requireContext();
        WindowsVmManager vmManager = new WindowsVmManager(ctx);
        String report = VirexonDiagnostics.buildReport(ctx, latestProbe, latestPriv, vmManager.listVms());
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
                        Toast.makeText(ctx, R.string.copy, Toast.LENGTH_SHORT).show();
                    }
                })
                .show();
    }
}
