package com.winlator.cmod;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.util.Log;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.collection.ArrayMap;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.preference.PreferenceManager;

import com.winlator.cmod.R;
import com.winlator.cmod.box86_64.Box86_64EditPresetDialog;
import com.winlator.cmod.box86_64.Box86_64Preset;
import com.winlator.cmod.box86_64.Box86_64PresetManager;
import com.winlator.cmod.container.Container;
import com.winlator.cmod.container.ContainerManager;
import com.winlator.cmod.contentdialog.ContentDialog;
import com.winlator.cmod.contents.ContentProfile;
import com.winlator.cmod.contents.ContentsManager;
import com.winlator.cmod.core.AppUtils;
import com.winlator.cmod.core.ArrayUtils;
import com.winlator.cmod.core.Callback;
import com.winlator.cmod.core.DefaultVersion;
import com.winlator.cmod.core.FileUtils;
import com.winlator.cmod.core.PreloaderDialog;
import com.winlator.cmod.core.StringUtils;
import com.winlator.cmod.core.TarCompressorUtils;
import com.winlator.cmod.core.WineInfo;
import com.winlator.cmod.core.WineUtils;
import com.winlator.cmod.inputcontrols.ControlElement;
import com.winlator.cmod.inputcontrols.ExternalController;
import com.winlator.cmod.inputcontrols.PreferenceKeys;
import com.winlator.cmod.midi.MidiManager;
import com.winlator.cmod.restore.RestoreActivity;
import com.winlator.cmod.widget.InputControlsView;
import com.winlator.cmod.xenvironment.ImageFs;
import com.winlator.cmod.xenvironment.ImageFsInstaller;

import dev.kryvanta.virexon.ShaderCacheManager;
import dev.kryvanta.virexon.VirexonDiagnostics;
import dev.kryvanta.virexon.VirexonPerfProfile;
import dev.kryvanta.virexon.update.VirexonCrashReporter;
import dev.kryvanta.virexon.update.VirexonUpdateChecker;

import org.json.JSONArray;
import org.json.JSONException;
import org.tukaani.xz.check.Check;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class SettingsFragment extends Fragment {
    public static final String DEFAULT_WINE_DEBUG_CHANNELS = "warn,err,fixme";
    private Callback<Uri> installSoundFontCallback;
    private PreloaderDialog preloaderDialog;
    public static final String DEFAULT_EXPORT_PATH = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) + "/Virexon/Frontend";
    private SharedPreferences preferences;

    private CheckBox cbXinputToggle;
    private CheckBox cbXTouchscreenToggle;

    private CheckBox cbGyroEnabled;
    private VirexonUpdateChecker.Listener updateSettingsListener;

    private boolean isRestoreAction = false;

    private boolean enableLegacyInputMode = false;

    private CheckBox cbEnableBigPictureMode;
    private CheckBox cbEnableCustomApiKey;
    private EditText etCustomApiKey;

    private CheckBox cbDarkMode;
    boolean isDarkMode;

    private static final int REQUEST_CODE_FRONTEND_EXPORT_PATH = 1002;
    private static final int REQUEST_CODE_INSTALL_SOUNDFONT = 1001;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHasOptionsMenu(false);
        preloaderDialog = new PreloaderDialog(getActivity());
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        applyDynamicStylesRecursively(view);


        ((AppCompatActivity)getActivity()).getSupportActionBar().setTitle(R.string.settings);
    }


    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.settings_fragment, container, false);
        final Context context = getContext();
        preferences = PreferenceManager.getDefaultSharedPreferences(context);

        isDarkMode = preferences.getBoolean("dark_mode", true);
        applyDynamicStyles(view, isDarkMode);

        cbDarkMode = view.findViewById(R.id.CBDarkMode);
        cbDarkMode.setChecked(preferences.getBoolean("dark_mode", true));

        cbDarkMode.setOnCheckedChangeListener((buttonView, isChecked) -> {
            SharedPreferences.Editor editor = preferences.edit();
            editor.putBoolean("dark_mode", isChecked);
            editor.apply();

            updateTheme(isChecked);
        });

        cbEnableBigPictureMode = view.findViewById(R.id.CBEnableBigPictureMode);
        cbEnableBigPictureMode.setChecked(preferences.getBoolean("enable_big_picture_mode", false));

        initCustomApiKeySettings(view);


        cbXinputToggle = view.findViewById(R.id.CBXinputToggle);
        cbXinputToggle.setChecked(preferences.getBoolean("xinput_toggle", false));

        cbXTouchscreenToggle = view.findViewById(R.id.CBXTouchscreenToggle);
        cbXTouchscreenToggle.setChecked(preferences.getBoolean("touchscreen_toggle", false));


        Button btConfigureAnalogSticks = view.findViewById(R.id.BTConfigureAnalogSticks);
        btConfigureAnalogSticks.setOnClickListener(v -> showAnalogStickConfigDialog());


        Button btnChooseFrontendExportPath = view.findViewById(R.id.BTChooseFrontendExportPath);
        TextView tvFrontendExportPath = view.findViewById(R.id.TVFrontendExportPath);

        String savedUriString = preferences.getString("frontend_export_uri", null);
        if (savedUriString == null) {
            tvFrontendExportPath.setText(DEFAULT_EXPORT_PATH);
        } else {
            Uri savedUri = Uri.parse(savedUriString);
            String displayPath = FileUtils.getFilePathFromUri(getContext(), savedUri);
            tvFrontendExportPath.setText(displayPath != null ? displayPath : savedUriString);
        }

        btnChooseFrontendExportPath.setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE); // Launch File Picker for directory selection
            startActivityForResult(intent, REQUEST_CODE_FRONTEND_EXPORT_PATH);
        });

        final Spinner sBox64Preset = view.findViewById(R.id.SBox64Preset);
        loadBox86_64PresetSpinners(view, sBox64Preset);

        final Spinner sMIDISoundFont = view.findViewById(R.id.SMIDISoundFont);

        sMIDISoundFont.setPopupBackgroundResource(isDarkMode ? R.drawable.content_dialog_background_dark : R.drawable.content_dialog_background);

        final View btInstallSF = view.findViewById(R.id.BTInstallSF);
        final View btRemoveSF = view.findViewById(R.id.BTRemoveSF);

        MidiManager.loadSFSpinnerWithoutDisabled(sMIDISoundFont);
        btInstallSF.setOnClickListener(v -> {
            installSoundFontCallback = uri -> {
                PreloaderDialog dialog = new PreloaderDialog(requireActivity());
                dialog.showOnUiThread(R.string.installing_content);
                MidiManager.installSF2File(context, uri, new MidiManager.OnSoundFontInstalledCallback() {
                    @Override
                    public void onSuccess() {
                        dialog.closeOnUiThread();
                        requireActivity().runOnUiThread(() -> {
                            ContentDialog.alert(context, R.string.sound_font_installed_success, null);
                            MidiManager.loadSFSpinnerWithoutDisabled(sMIDISoundFont);
                        });
                    }

                    @Override
                    public void onFailed(int reason) {
                        dialog.closeOnUiThread();
                        int resId = switch (reason) {
                            case MidiManager.ERROR_BADFORMAT -> R.string.sound_font_bad_format;
                            case MidiManager.ERROR_EXIST -> R.string.sound_font_already_exist;
                            default -> R.string.sound_font_installed_failed;
                        };
                        requireActivity().runOnUiThread(() -> ContentDialog.alert(context, resId, null));
                    }
                });
            };

            openFile(REQUEST_CODE_INSTALL_SOUNDFONT);
        });

        btRemoveSF.setOnClickListener(v -> {
            if (sMIDISoundFont.getSelectedItemPosition() != 0) {
                ContentDialog.confirm(context, R.string.do_you_want_to_remove_this_sound_font, () -> {
                    if (MidiManager.removeSF2File(context, sMIDISoundFont.getSelectedItem().toString())) {
                        AppUtils.showToast(context, R.string.sound_font_removed_success);
                        MidiManager.loadSFSpinnerWithoutDisabled(sMIDISoundFont);
                    } else
                        AppUtils.showToast(context, R.string.sound_font_removed_failed);
                });
            } else
                AppUtils.showToast(context, R.string.cannot_remove_default_sound_font);
        });

        final CheckBox cbUseDRI3 = view.findViewById(R.id.CBUseDRI3);
        cbUseDRI3.setChecked(preferences.getBoolean("use_dri3", true));

        final CheckBox cbEnableWineDebug = view.findViewById(R.id.CBEnableWineDebug);
        cbEnableWineDebug.setChecked(preferences.getBoolean("enable_wine_debug", false));

        final ArrayList<String> wineDebugChannels = new ArrayList<>(Arrays.asList(preferences.getString("wine_debug_channels", DEFAULT_WINE_DEBUG_CHANNELS).split(",")));
        loadWineDebugChannels(view, wineDebugChannels);

        final CheckBox cbEnableBox86_64Logs = view.findViewById(R.id.CBEnableBox86_64Logs);
        cbEnableBox86_64Logs.setChecked(preferences.getBoolean("enable_box86_64_logs", false));

        final TextView tvCursorSpeed = view.findViewById(R.id.TVCursorSpeed);
        final SeekBar sbCursorSpeed = view.findViewById(R.id.SBCursorSpeed);
        sbCursorSpeed.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                tvCursorSpeed.setText(progress+"%");
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        sbCursorSpeed.setProgress((int)(preferences.getFloat("cursor_speed", 1.0f) * 100));

        final CheckBox cbEnableFileProvider = view.findViewById(R.id.CBEnableFileProvider);
        final View btHelpFileProvider = view.findViewById(R.id.BTHelpFileProvider);

        cbEnableFileProvider.setChecked(preferences.getBoolean("enable_file_provider", true));
        cbEnableFileProvider.setOnClickListener(v -> AppUtils.showToast(context, R.string.take_effect_next_startup));
        btHelpFileProvider.setOnClickListener(v -> AppUtils.showHelpBox(context, v, R.string.help_file_provider));

        final CheckBox cbOpenInBrowser = view.findViewById(R.id.CBOpenWithAndroidBrowser);
        cbOpenInBrowser.setChecked(preferences.getBoolean("open_with_android_browser", false));

        final CheckBox cbShareClipboard = view.findViewById(R.id.CBShareAndroidClipboard);
        cbShareClipboard.setChecked(preferences.getBoolean("share_android_clipboard", false));

        final CheckBox CBEnablePebLogs = view.findViewById(R.id.CBEnablePebLogs);
        CBEnablePebLogs.setChecked(preferences.getBoolean("enable_peb_logs", false));

        view.findViewById(R.id.BTReInstallImagefs).setOnClickListener(v -> {
            ContentDialog.confirm(context, R.string.do_you_want_to_reinstall_imagefs, () -> ImageFsInstaller.installFromAssets((MainActivity) getActivity()));
        });

        Button btnBackupData = view.findViewById(R.id.BTBackupData);
        btnBackupData.setOnClickListener(v -> {
            showBackupConfirmationDialog();
        });

        Button btnRestoreData = view.findViewById(R.id.BTRestoreData);
        btnRestoreData.setOnClickListener(v -> {
            selectBackupFileForRestore();
        });

        Button btClearShaderCache = view.findViewById(R.id.BTClearShaderCache);
        if (btClearShaderCache != null) {
            btClearShaderCache.setOnClickListener(v -> clearShaderCachesAsync(context));
        }

        Button btPerfProfile = view.findViewById(R.id.BTPerfProfile);
        if (btPerfProfile != null) {
            updatePerfProfileButtonText(btPerfProfile);
            btPerfProfile.setOnClickListener(v -> showPerfProfilePicker(context, btPerfProfile));
        }

        setupUpdatesSection(view, context);

        view.findViewById(R.id.BTConfirm).setOnClickListener((v) -> {
            SharedPreferences.Editor editor = preferences.edit();

            editor.putBoolean("dark_mode", cbDarkMode.isChecked());
            editor.putString("box64_preset", Box86_64PresetManager.getSpinnerSelectedId(sBox64Preset));
            editor.putBoolean("use_dri3", cbUseDRI3.isChecked());
            editor.putFloat("cursor_speed", sbCursorSpeed.getProgress() / 100.0f);
            editor.putBoolean("enable_wine_debug", cbEnableWineDebug.isChecked());
            editor.putBoolean("enable_box86_64_logs", cbEnableBox86_64Logs.isChecked());
            editor.putBoolean("xinput_toggle", cbXinputToggle.isChecked()); // Save xinput toggle state
            editor.putBoolean("touchscreen_toggle", cbXTouchscreenToggle.isChecked()); // Save touchscreen toggle state
            editor.putBoolean("enable_file_provider", cbEnableFileProvider.isChecked());
            editor.putBoolean("open_with_android_browser", cbOpenInBrowser.isChecked());
            editor.putBoolean("share_android_clipboard", cbShareClipboard.isChecked());
            editor.putBoolean("enable_peb_logs", CBEnablePebLogs.isChecked());


            if (!wineDebugChannels.isEmpty()) {
                editor.putString("wine_debug_channels", String.join(",", wineDebugChannels));
            } else if (preferences.contains("wine_debug_channels")) {
                editor.remove("wine_debug_channels");
            }
            else if (preferences.contains("wine_debug_channels")) editor.remove("wine_debug_channels");

            editor.putBoolean("legacy_mode_enabled", enableLegacyInputMode); // Save the 7.1.2 legacy mode state

            editor.putBoolean("enable_big_picture_mode", ((CheckBox) view.findViewById(R.id.CBEnableBigPictureMode)).isChecked());
            saveCustomApiKeySettings(editor);

            if (editor.commit()) {
                if (getActivity() instanceof MainActivity) {
                    ((MainActivity) getActivity()).selectPrimaryTab(R.id.main_menu_containers);
                }
            }
        });


        return view;
    }

    public static int getPerfProfileLabelRes(VirexonPerfProfile profile) {
        if (profile == null) return R.string.perf_balanced;
        switch (profile) {
            case POWER_SAVER:
                return R.string.perf_power_saver;
            case GAMING:
                return R.string.perf_gaming;
            case BALANCED:
            default:
                return R.string.perf_balanced;
        }
    }

    private void updatePerfProfileButtonText(Button btn) {
        VirexonPerfProfile current = VirexonPerfProfile.fromKey(
                preferences.getString(VirexonPerfProfile.PREF_KEY, VirexonPerfProfile.BALANCED.key));
        btn.setText(getString(R.string.perf_profile_button) + ": " + getString(getPerfProfileLabelRes(current)));
    }

    private void showPerfProfilePicker(Context context, Button btn) {
        final VirexonPerfProfile[] values = {
                VirexonPerfProfile.POWER_SAVER,
                VirexonPerfProfile.BALANCED,
                VirexonPerfProfile.GAMING
        };
        final String[] labels = {
                getString(R.string.perf_power_saver),
                getString(R.string.perf_balanced),
                getString(R.string.perf_gaming)
        };
        VirexonPerfProfile current = VirexonPerfProfile.fromKey(
                preferences.getString(VirexonPerfProfile.PREF_KEY, VirexonPerfProfile.BALANCED.key));
        int checked = 1;
        for (int i = 0; i < values.length; i++) {
            if (values[i] == current) checked = i;
        }
        new AlertDialog.Builder(context)
                .setTitle(R.string.perf_profile_button)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    preferences.edit().putString(VirexonPerfProfile.PREF_KEY, values[which].key).apply();
                    updatePerfProfileButtonText(btn);
                    AppUtils.showToast(context, labels[which]);
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void clearShaderCachesAsync(Context context) {
        final Context appCtx = context.getApplicationContext();
        preloaderDialog.showOnUiThread(R.string.loading);
        ExecutorService shaderExecutor = Executors.newSingleThreadExecutor();
        try {
            shaderExecutor.execute(() -> {
                ImageFs fs = ImageFs.find(appCtx);
                List<File> roots = ShaderCacheManager.defaultRoots(
                        new File(fs.home_path),
                        fs.getTmpDir(),
                        new File(fs.getRootDir(), "tmp")
                );
                ShaderCacheManager.ClearResult res = ShaderCacheManager.clearShaderCaches(roots);
                Activity act = getActivity();
                if (act != null && isAdded()) {
                    act.runOnUiThread(() -> {
                        preloaderDialog.closeOnUiThread();
                        if (isAdded()) {
                            double mb = res.bytesFreed / (1024.0 * 1024.0);
                            String msg = getString(R.string.shader_cache_cleared, res.filesDeleted, mb);
                            AppUtils.showToast(act, msg);
                        }
                    });
                }
            });
        } finally {
            shaderExecutor.shutdown();
        }
    }

    private void updateTheme(boolean isDarkMode) {
        if (isDarkMode) {
            getActivity().setTheme(R.style.AppTheme_Dark);
        } else {
            getActivity().setTheme(R.style.AppTheme);
        }

        getActivity().recreate();
    }


    private void applyDynamicStyles(View view, boolean isDarkMode) {

        Spinner sBox64Preset = view.findViewById(R.id.SBox64Preset);
        sBox64Preset.setPopupBackgroundResource(isDarkMode ? R.drawable.content_dialog_background_dark : R.drawable.content_dialog_background);

    }

    private void applyDynamicStylesRecursively(View view) {
        TextView box86box64Label = view.findViewById(R.id.TVBox86Box64);
        applyFieldSetLabelStyle(box86box64Label, isDarkMode);

        TextView soundLabel = view.findViewById(R.id.TVSound);
        applyFieldSetLabelStyle(soundLabel, isDarkMode);

        TextView themeLabel = view.findViewById(R.id.TVTheme);
        applyFieldSetLabelStyle(themeLabel, isDarkMode);

        TextView shortcutSettingsLabel = view.findViewById(R.id.TVShortcutSettings);
        applyFieldSetLabelStyle(shortcutSettingsLabel, isDarkMode);

        TextView bigPictureModeLabel = view.findViewById(R.id.TVBigPictureMode);
        applyFieldSetLabelStyle(bigPictureModeLabel, isDarkMode);

        TextView tvCustomApiKey = view.findViewById(R.id.TVCustomApiKey);
        applyFieldSetLabelStyle(tvCustomApiKey, isDarkMode);


        TextView xServerLabel = view.findViewById(R.id.TVXServer);
        applyFieldSetLabelStyle(xServerLabel, isDarkMode);


        TextView gameControllerLabel = view.findViewById(R.id.TVGameControllerLabel);
        applyFieldSetLabelStyle(gameControllerLabel, isDarkMode);

        TextView logsLabel = view.findViewById(R.id.TVLogs);
        applyFieldSetLabelStyle(logsLabel, isDarkMode);

        TextView experimentalLabel = view.findViewById(R.id.TVExperimental);
        applyFieldSetLabelStyle(experimentalLabel, isDarkMode);

        TextView ImageFsLabel = view.findViewById(R.id.TVImageFs);
        applyFieldSetLabelStyle(ImageFsLabel, isDarkMode);

        TextView updatesLabel = view.findViewById(R.id.TVUpdatesLabel);
        if (updatesLabel != null) {
            applyFieldSetLabelStyle(updatesLabel, isDarkMode);
        }

    }

    private void setupUpdatesSection(View view, Context context) {
        final TextView tvVersion = view.findViewById(R.id.TVUpdateVersion);
        final TextView tvStatus = view.findViewById(R.id.TVUpdateStatus);
        final Button btInstall = view.findViewById(R.id.BTUpdateInstall);
        final Button btCheck = view.findViewById(R.id.BTCheckUpdates);
        final CheckBox cbAuto = view.findViewById(R.id.CBAutoCheckUpdates);
        final Button btCopyDiag = view.findViewById(R.id.BTCopyDiagnostics);
        final Button btReportBug = view.findViewById(R.id.BTReportBug);
        final TextView tvOrgFooter = view.findViewById(R.id.TVOrgFooter);
        if (tvVersion == null || btCheck == null || cbAuto == null) return;

        if (btCopyDiag != null) {
            btCopyDiag.setOnClickListener(v -> {
                String report = VirexonDiagnostics.buildReport(context, null, null, null);
                ClipboardManager cm = context.getSystemService(ClipboardManager.class);
                if (cm != null && report != null && !report.isEmpty()) {
                    cm.setPrimaryClip(ClipData.newPlainText("Virexon diagnostics", report));
                    Toast.makeText(context, R.string.diagnostics_copied, Toast.LENGTH_SHORT).show();
                }
            });
        }
        if (btReportBug != null) {
            btReportBug.setOnClickListener(v ->
                    VirexonUpdateChecker.openUrl(context, VirexonCrashReporter.bugReportUrl()));
        }

        final VirexonUpdateChecker checker = VirexonUpdateChecker.getInstance();
        checker.init(context);

        Runnable syncUi = () -> {
            if (!isAdded()) return;
            tvVersion.setText("Virexon v" + checker.getCurrentVersion());
            if (tvOrgFooter != null) {
                tvOrgFooter.setText("Virexon " + checker.getCurrentVersion() + " - Kryvanta");
            }
            String status = checker.isChecking()
                    ? getString(R.string.update_checking)
                    : checker.getLastResult();
            if (tvStatus != null) {
                if (status != null && !status.isEmpty()) {
                    tvStatus.setVisibility(View.VISIBLE);
                    tvStatus.setText(status);
                } else {
                    tvStatus.setVisibility(View.GONE);
                }
            }
            VirexonUpdateChecker.Release rel = checker.getAvailable();
            if (btInstall != null) {
                if (rel != null) {
                    btInstall.setVisibility(View.VISIBLE);
                    String stepText = checker.getStepText(context);
                    btInstall.setText(stepText != null ? stepText : getString(R.string.update_install, rel.version));
                    btInstall.setEnabled(!checker.isBusyInstalling());
                } else {
                    btInstall.setVisibility(View.GONE);
                }
            }
            btCheck.setEnabled(!checker.isChecking());
            cbAuto.setChecked(checker.isAutomatic());
        };

        if (btInstall != null) {
            btInstall.setOnClickListener(v -> checker.download(context));
        }
        btCheck.setOnClickListener(v -> checker.check(context, true));
        cbAuto.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (checker.isAutomatic() != isChecked) {
                checker.setAutomatic(context, isChecked);
            }
        });

        if (updateSettingsListener != null) {
            checker.removeListener(updateSettingsListener);
        }
        updateSettingsListener = syncUi::run;
        checker.addListener(updateSettingsListener);
        syncUi.run();
    }

    @Override
    public void onDestroyView() {
        if (updateSettingsListener != null) {
            VirexonUpdateChecker.getInstance().removeListener(updateSettingsListener);
            updateSettingsListener = null;
        }
        super.onDestroyView();
    }

    private void applyFieldSetLabelStyle(TextView textView, boolean isDarkMode) {

        if (isDarkMode) {
            textView.setTextColor(Color.parseColor("#cccccc"));
            textView.setBackgroundResource(R.color.window_background_color_dark);
        } else {
            textView.setTextColor(Color.parseColor("#bdbdbd"));
            textView.setBackgroundResource(R.color.window_background_color);
        }
    }

    private void initCustomApiKeySettings(View view) {
        cbEnableCustomApiKey = view.findViewById(R.id.CBEnableCustomApiKey);
        etCustomApiKey = view.findViewById(R.id.ETCustomApiKey);

        boolean isCustomApiKeyEnabled = preferences.getBoolean("enable_custom_api_key", false);
        String customApiKey = preferences.getString("custom_api_key", "");

        cbEnableCustomApiKey.setChecked(isCustomApiKeyEnabled);
        etCustomApiKey.setText(customApiKey);

        etCustomApiKey.setVisibility(isCustomApiKeyEnabled ? View.VISIBLE : View.GONE);

        cbEnableCustomApiKey.setOnCheckedChangeListener((buttonView, isChecked) -> {
            etCustomApiKey.setVisibility(isChecked ? View.VISIBLE : View.GONE);
        });

        view.findViewById(R.id.BTHelpApiKey).setOnClickListener(v -> {
            String url = "https://www.steamgriddb.com/profile/preferences/api";
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            startActivity(intent);
        });
    }

    private void saveCustomApiKeySettings(SharedPreferences.Editor editor) {
        boolean isCustomApiKeyEnabled = cbEnableCustomApiKey.isChecked();
        editor.putBoolean("enable_custom_api_key", isCustomApiKeyEnabled);

        if (isCustomApiKeyEnabled) {
            String customApiKey = etCustomApiKey.getText().toString().trim();
            editor.putString("custom_api_key", customApiKey);
        } else {
            editor.remove("custom_api_key");
        }
    }

    private void loadBox86_64PresetSpinners(View view, final Spinner sBox64Preset) {
        final ArrayMap<String, Spinner> spinners = new ArrayMap<String, Spinner>() {{
            put("box64", sBox64Preset);
        }};
        final Context context = getContext();

        Callback<String> updateSpinner = (prefix) -> {
            Box86_64PresetManager.loadSpinner(prefix, spinners.get(prefix), preferences.getString(prefix+"_preset", Box86_64Preset.COMPATIBILITY));
        };

        Callback<String> onAddPreset = (prefix) -> {
            Box86_64EditPresetDialog dialog = new Box86_64EditPresetDialog(context, prefix, null);
            dialog.setOnConfirmCallback(() -> updateSpinner.call(prefix));
            dialog.show();
        };

        Callback<String> onEditPreset = (prefix) -> {
            Box86_64EditPresetDialog dialog = new Box86_64EditPresetDialog(context, prefix, Box86_64PresetManager.getSpinnerSelectedId(spinners.get(prefix)));
            dialog.setOnConfirmCallback(() -> updateSpinner.call(prefix));
            dialog.show();
        };

        Callback<String> onDuplicatePreset = (prefix) -> ContentDialog.confirm(context, R.string.do_you_want_to_duplicate_this_preset, () -> {
            Spinner spinner = spinners.get(prefix);
            Box86_64PresetManager.duplicatePreset(prefix, context, Box86_64PresetManager.getSpinnerSelectedId(spinner));
            updateSpinner.call(prefix);
            spinner.setSelection(spinner.getCount()-1);
        });

        Callback<String> onRemovePreset = (prefix) -> {
            final String presetId = Box86_64PresetManager.getSpinnerSelectedId(spinners.get(prefix));
            if (!presetId.startsWith(Box86_64Preset.CUSTOM)) {
                AppUtils.showToast(context, R.string.you_cannot_remove_this_preset);
                return;
            }
            ContentDialog.confirm(context, R.string.do_you_want_to_remove_this_preset, () -> {
                Box86_64PresetManager.removePreset(prefix, context, presetId);
                updateSpinner.call(prefix);
            });
        };

        updateSpinner.call("box64");

        view.findViewById(R.id.BTAddBox64Preset).setOnClickListener((v) -> onAddPreset.call("box64"));
        view.findViewById(R.id.BTEditBox64Preset).setOnClickListener((v) -> onEditPreset.call("box64"));
        view.findViewById(R.id.BTDuplicateBox64Preset).setOnClickListener((v) -> onDuplicatePreset.call("box64"));
        view.findViewById(R.id.BTRemoveBox64Preset).setOnClickListener((v) -> onRemovePreset.call("box64"));
    }


    private void openFile(int requestCode) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");

        getActivity().startActivityFromFragment(this, intent, requestCode);
    }


    private void loadWineDebugChannels(final View view, final ArrayList<String> debugChannels) {
        final Context context = getContext();
        LinearLayout container = view.findViewById(R.id.LLWineDebugChannels);
        container.removeAllViews();

        LayoutInflater inflater = LayoutInflater.from(context);
        View itemView = inflater.inflate(R.layout.wine_debug_channel_list_item, container, false);
        itemView.findViewById(R.id.TextView).setVisibility(View.GONE);
        itemView.findViewById(R.id.BTRemove).setVisibility(View.GONE);

        View addButton = itemView.findViewById(R.id.BTAdd);
        addButton.setVisibility(View.VISIBLE);
        addButton.setOnClickListener((v) -> {
            JSONArray jsonArray = null;
            try {
                jsonArray = new JSONArray(FileUtils.readString(context, "wine_debug_channels.json"));
            }
            catch (JSONException e) {}

            final String[] items = ArrayUtils.toStringArray(jsonArray);
            ContentDialog.showMultipleChoiceList(context, R.string.wine_debug_channel, items, (selectedPositions) -> {
                for (int selectedPosition : selectedPositions) if (!debugChannels.contains(items[selectedPosition])) debugChannels.add(items[selectedPosition]);
                loadWineDebugChannels(view, debugChannels);
            });
        });

        View resetButton = itemView.findViewById(R.id.BTReset);
        resetButton.setVisibility(View.VISIBLE);
        resetButton.setOnClickListener((v) -> {
            debugChannels.clear();
            debugChannels.addAll(Arrays.asList(DEFAULT_WINE_DEBUG_CHANNELS.split(",")));
            loadWineDebugChannels(view, debugChannels);
        });
        container.addView(itemView);

        for (int i = 0; i < debugChannels.size(); i++) {
            itemView = inflater.inflate(R.layout.wine_debug_channel_list_item, container, false);
            TextView textView = itemView.findViewById(R.id.TextView);
            textView.setText(debugChannels.get(i));
            final int index = i;
            itemView.findViewById(R.id.BTRemove).setOnClickListener((v) -> {
                debugChannels.remove(index);
                loadWineDebugChannels(view, debugChannels);
            });
            container.addView(itemView);
        }
    }

    public static void resetEmulatorsVersion(AppCompatActivity activity) {
        SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(activity);
        SharedPreferences.Editor editor = preferences.edit();
        editor.remove("current_box64_version");
        editor.remove("current_wowbox64_version");
        editor.remove("current_fexcore_version");
        editor.apply();
    }


    private void showBackupConfirmationDialog() {
        new AlertDialog.Builder(getContext())
                .setTitle("Backup Data")
                .setMessage("Do you want to create a backup of the app's data directory?")
                .setPositiveButton("Yes", (dialog, which) -> backupAppData())
                .setNegativeButton("No", null)
                .show();
    }

    private void backupAppData() {
        File dataDir = getContext().getFilesDir().getParentFile(); // App's data directory
        File backupFile = new File(Environment.getExternalStorageDirectory(), "app_data_backup.tar");

        preloaderDialog.showOnUiThread(R.string.backing_up_data);

        ExecutorService compressionExecutor = Executors.newSingleThreadExecutor();
        try {
            compressionExecutor.execute(() -> {
                try {
                    TarCompressorUtils.archive(new File[]{dataDir}, backupFile, file -> {
                        // Exclude the problematic directory
                        String excludePath = "imagefs/tmp/.sysvshm";
                        return !file.getAbsolutePath().contains(excludePath);
                    });
                    Activity act = getActivity();
                    if (act != null && isAdded()) {
                        act.runOnUiThread(() -> {
                            preloaderDialog.closeOnUiThread();
                            AppUtils.showToast(act, "Backup completed: " + backupFile.getPath());
                        });
                    }
                } catch (Exception e) {
                    Activity act = getActivity();
                    if (act != null && isAdded()) {
                        act.runOnUiThread(() -> {
                            preloaderDialog.closeOnUiThread();
                            AppUtils.showToast(act, "Backup failed.");
                        });
                    }
                }
            });
        } finally {
            compressionExecutor.shutdown();
        }
    }


    private void selectBackupFileForRestore() {
        isRestoreAction = true; // Set the flag to indicate a restore operation
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, MainActivity.OPEN_FILE_REQUEST_CODE);
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (resultCode == Activity.RESULT_OK && data != null) {
            Uri uri = data.getData();

            if (uri != null) {
                switch (requestCode) {
                    case MainActivity.OPEN_FILE_REQUEST_CODE:
                        if (isRestoreAction) {
                            restoreAppData(uri);
                            isRestoreAction = false;  // Reset the flag
                        }
                        break;

                    case REQUEST_CODE_FRONTEND_EXPORT_PATH:
                        SharedPreferences.Editor editor = preferences.edit();
                        editor.putString("frontend_export_uri", uri.toString());
                        editor.apply();

                        try {
                            requireContext().getContentResolver().takePersistableUriPermission(
                                    uri,
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                            );
                        } catch (SecurityException e) {
                            AppUtils.showToast(getContext(), "Unable to take persistable permissions: " + e.getMessage());
                        }

                        String fullPath = FileUtils.getFilePathFromUri(getContext(), uri);

                        TextView tvFrontendExportPath = getView().findViewById(R.id.TVFrontendExportPath);
                        tvFrontendExportPath.setText(fullPath != null ? fullPath : uri.toString());
                        break;

                    case REQUEST_CODE_INSTALL_SOUNDFONT:
                        if (installSoundFontCallback != null) {
                            try {
                                installSoundFontCallback.call(uri);
                            } catch (Exception e) {
                                AppUtils.showToast(getContext(), R.string.unable_to_install_soundfont);
                            } finally {
                                installSoundFontCallback = null;
                            }
                        }
                        break;

                    default:
                        break;
                }
            }
        }
    }

    private void restoreAppData(Uri backupUri) {
        if (getActivity() != null) {  // Ensure the activity is not null
            Intent intent = new Intent(getActivity(), RestoreActivity.class);
            intent.setData(backupUri);
            startActivity(intent);
            getActivity().finish(); // Close the main activity
        }
    }


    private void onRestoreSuccess() {
        getActivity().runOnUiThread(() -> {
            preloaderDialog.closeOnUiThread();
            AppUtils.showToast(getContext(), "Data restored successfully.");
            AppUtils.restartApplication(getActivity());  // Restart the app to apply changes
        });
    }

    private void onRestoreFailed() {
        getActivity().runOnUiThread(() -> {
            preloaderDialog.closeOnUiThread();
            AppUtils.showToast(getContext(), "Data restore failed.");
        });
    }


    private void showAnalogStickConfigDialog() {
        LayoutInflater inflater = LayoutInflater.from(getContext());
        View dialogView = inflater.inflate(R.layout.analog_stick_config_dialog, null);

        AlertDialog.Builder builder = new AlertDialog.Builder(getContext());
        builder.setView(dialogView);
        builder.setTitle("Configure Analog Sticks");
        builder.setCancelable(false);

        SeekBar sbLeftDeadzone = dialogView.findViewById(R.id.SBLeftDeadzone);
        TextView tvLeftDeadzone = dialogView.findViewById(R.id.TVLeftDeadzone);

        SeekBar sbLeftSensitivity = dialogView.findViewById(R.id.SBLeftSensitivity);
        TextView tvLeftSensitivity = dialogView.findViewById(R.id.TVLeftSensitivity);

        SeekBar sbRightDeadzone = dialogView.findViewById(R.id.SBRightDeadzone);
        TextView tvRightDeadzone = dialogView.findViewById(R.id.TVRightDeadzone);

        SeekBar sbRightSensitivity = dialogView.findViewById(R.id.SBRightSensitivity);
        TextView tvRightSensitivity = dialogView.findViewById(R.id.TVRightSensitivity);

        CheckBox cbInvertLeftX = dialogView.findViewById(R.id.CBInvertLeftStickX);
        CheckBox cbInvertLeftY = dialogView.findViewById(R.id.CBInvertLeftStickY);
        CheckBox cbInvertRightX = dialogView.findViewById(R.id.CBInvertRightStickX);
        CheckBox cbInvertRightY = dialogView.findViewById(R.id.CBInvertRightStickY);

        CheckBox cbLeftStickSquareDeadzone = dialogView.findViewById(R.id.CBLeftStickSquareDeadzone);

        float currentDeadzoneLeft = preferences.getFloat(PreferenceKeys.DEADZONE_LEFT, 0.1f) * 100; // Convert to percentage
        float currentDeadzoneRight = preferences.getFloat(PreferenceKeys.DEADZONE_RIGHT, 0.1f) * 100;
        float currentSensitivityLeft = preferences.getFloat(PreferenceKeys.SENSITIVITY_LEFT, 1.0f) * 100; // Convert to percentage
        float currentSensitivityRight = preferences.getFloat(PreferenceKeys.SENSITIVITY_RIGHT, 1.0f) * 100;
        boolean squareDeadzoneLeft = preferences.getBoolean(PreferenceKeys.SQUARE_DEADZONE_LEFT, false);

        boolean invertLeftX = preferences.getBoolean(PreferenceKeys.INVERT_LEFT_X, false);
        boolean invertLeftY = preferences.getBoolean(PreferenceKeys.INVERT_LEFT_Y, false);
        boolean invertRightX = preferences.getBoolean(PreferenceKeys.INVERT_RIGHT_X, false);
        boolean invertRightY = preferences.getBoolean(PreferenceKeys.INVERT_RIGHT_Y, false);

        sbLeftDeadzone.setProgress((int) currentDeadzoneLeft);
        tvLeftDeadzone.setText("Deadzone: " + sbLeftDeadzone.getProgress() + "%");

        sbLeftSensitivity.setProgress((int) currentSensitivityLeft);
        tvLeftSensitivity.setText("Sensitivity: " + sbLeftSensitivity.getProgress() + "%");

        sbRightDeadzone.setProgress((int) currentDeadzoneRight);
        tvRightDeadzone.setText("Deadzone: " + sbRightDeadzone.getProgress() + "%");

        sbRightSensitivity.setProgress((int) currentSensitivityRight);
        tvRightSensitivity.setText("Sensitivity: " + sbRightSensitivity.getProgress() + "%");

        cbInvertLeftX.setChecked(invertLeftX);
        cbInvertLeftY.setChecked(invertLeftY);
        cbInvertRightX.setChecked(invertRightX);
        cbInvertRightY.setChecked(invertRightY);

        cbLeftStickSquareDeadzone.setChecked(squareDeadzoneLeft);

        sbLeftDeadzone.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                tvLeftDeadzone.setText("Deadzone: " + progress + "%");
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        sbLeftSensitivity.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                tvLeftSensitivity.setText("Sensitivity: " + progress + "%");
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        sbRightDeadzone.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                tvRightDeadzone.setText("Deadzone: " + progress + "%");
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        sbRightSensitivity.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                tvRightSensitivity.setText("Sensitivity: " + progress + "%");
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        builder.setPositiveButton("Save", (dialog, which) -> {
            float newDeadzoneLeft = sbLeftDeadzone.getProgress() / 100.0f;
            float newDeadzoneRight = sbRightDeadzone.getProgress() / 100.0f;
            float newSensitivityLeft = sbLeftSensitivity.getProgress() / 100.0f;
            float newSensitivityRight = sbRightSensitivity.getProgress() / 100.0f;

            boolean newInvertLeftX = cbInvertLeftX.isChecked();
            boolean newInvertLeftY = cbInvertLeftY.isChecked();
            boolean newInvertRightX = cbInvertRightX.isChecked();
            boolean newInvertRightY = cbInvertRightY.isChecked();

            SharedPreferences.Editor editor = preferences.edit();
            editor.putFloat(PreferenceKeys.DEADZONE_LEFT, newDeadzoneLeft);
            editor.putFloat(PreferenceKeys.DEADZONE_RIGHT, newDeadzoneRight);
            editor.putFloat(PreferenceKeys.SENSITIVITY_LEFT, newSensitivityLeft);
            editor.putFloat(PreferenceKeys.SENSITIVITY_RIGHT, newSensitivityRight);
            editor.putBoolean(PreferenceKeys.INVERT_LEFT_X, newInvertLeftX);
            editor.putBoolean(PreferenceKeys.INVERT_LEFT_Y, newInvertLeftY);
            editor.putBoolean(PreferenceKeys.INVERT_RIGHT_X, newInvertRightX);
            editor.putBoolean(PreferenceKeys.INVERT_RIGHT_Y, newInvertRightY);
            editor.putBoolean(PreferenceKeys.SQUARE_DEADZONE_LEFT, cbLeftStickSquareDeadzone.isChecked());
            editor.apply();


        });

        builder.setNegativeButton("Cancel", null);

        AlertDialog dialog = builder.create();
        dialog.show();
    }

}
