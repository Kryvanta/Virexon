package com.winlator.cmod;

import dev.kryvanta.virexon.ui.ConfigFragment;
import dev.kryvanta.virexon.ui.GetOsFragment;
import dev.kryvanta.virexon.ui.MachinesFragment;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.Html;
import android.text.method.LinkMovementMethod;
import android.util.Log;
import android.view.MenuItem;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.IntRange;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.preference.PreferenceManager;

import com.winlator.cmod.R;
import com.winlator.cmod.contentdialog.ContentDialog;
import com.winlator.cmod.contentdialog.SaveEditDialog;
import com.winlator.cmod.contentdialog.SaveSettingsDialog;
import com.winlator.cmod.contents.ContentProfile;
import com.winlator.cmod.contents.ContentsManager;
import com.winlator.cmod.core.Callback;
import com.winlator.cmod.core.PreloaderDialog;
import com.winlator.cmod.container.ContainerManager;
import com.winlator.cmod.inputcontrols.ControllerManager;
import com.winlator.cmod.saves.Save;
import com.winlator.cmod.saves.SaveManager;
import com.winlator.cmod.xenvironment.ImageFsInstaller;

import dev.kryvanta.virexon.privilege.VirexonPrivilegeManager;
import dev.kryvanta.virexon.update.VirexonCrashReporter;
import dev.kryvanta.virexon.update.VirexonUpdateChecker;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {
    public static final @IntRange(from = 1, to = 19) byte CONTAINER_PATTERN_COMPRESSION_LEVEL = 9;
    public static final byte PERMISSION_WRITE_EXTERNAL_STORAGE_REQUEST_CODE = 1;
    public static final byte OPEN_FILE_REQUEST_CODE = 2;
    public static final byte EDIT_INPUT_CONTROLS_REQUEST_CODE = 3;
    public static final byte OPEN_DIRECTORY_REQUEST_CODE = 4;
    public static final int TAB_TOOLS_ID = -1001;
    public static final int TAB_GET_OS_WINDOWS_ID = -1002;
    private static final int HUB_MACHINES = 0;
    private static final int HUB_GET_OS = 1;
    private static final int HUB_CONFIG = 2;
    private View bottomNav;
    private View brandBadge;
    private View subTabBar;
    private TextView subTab1;
    private TextView subTab2;
    private TextView subTab3;
    private View navTabMachines;
    private View navTabGetOs;
    private View navTabConfig;
    private View navIndMachines;
    private View navIndGetOs;
    private View navIndConfig;
    private ImageView navIconMachines;
    private ImageView navIconGetOs;
    private ImageView navIconConfig;
    private TextView navLabelMachines;
    private TextView navLabelGetOs;
    private TextView navLabelConfig;
    private View updateBanner;
    private TextView tvUpdateBannerTitle;
    private TextView tvUpdateBannerDetail;
    private Button btUpdateBannerInstall;
    private final VirexonUpdateChecker.Listener updateBannerListener = this::refreshUpdateBanner;
    private int activeHubTab = HUB_MACHINES;
    private int activePrimaryTabId = R.id.main_menu_windows_vm;
    private int machinesSubId = R.id.main_menu_windows_vm;
    private int getOsSubId = TAB_GET_OS_WINDOWS_ID;
    private int configSubId = TAB_TOOLS_ID;
    public final PreloaderDialog preloaderDialog = new PreloaderDialog(this);
    private boolean editInputControls = false;
    private int selectedProfileId;
    private Callback<Uri> openFileCallback;
    private SharedPreferences sharedPreferences;

    private SaveSettingsDialog saveSettingsDialog;
    private SaveEditDialog saveEditDialog;
    private SaveManager saveManager;
    private ContainerManager containerManager;

    private SaveEditDialog currentSaveEditDialog;

    private boolean isDarkMode;

    private boolean allAccessFilesDialogDismissed = false;


    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ControllerManager.getInstance().init(getApplicationContext());
        VirexonPrivilegeManager.init(getApplicationContext());
        VirexonCrashReporter.install(getApplicationContext());
        VirexonUpdateChecker.getInstance().init(getApplicationContext());


        SharedPreferences sharedPreferences = PreferenceManager.getDefaultSharedPreferences(this);

        boolean isBigPictureModeEnabled = sharedPreferences.getBoolean("enable_big_picture_mode", false);

        if (isBigPictureModeEnabled) {
            Intent intent = new Intent(MainActivity.this, BigPictureActivity.class);
            startActivity(intent);
        }

        sharedPreferences = PreferenceManager.getDefaultSharedPreferences(this);
        isDarkMode = sharedPreferences.getBoolean("dark_mode", true);

        if (isDarkMode) {
            setTheme(R.style.AppTheme_Dark);
            getWindow().setStatusBarColor(getColor(R.color.suite_bg));
            getWindow().setNavigationBarColor(getColor(R.color.suite_nav_bg));
        } else {
            setTheme(R.style.AppTheme);
        }


        setContentView(R.layout.main_activity);

        bottomNav = findViewById(R.id.LLBottomNav);
        brandBadge = findViewById(R.id.FLBrandBadge);
        subTabBar = findViewById(R.id.LLSubTabBar);
        subTab1 = findViewById(R.id.SubTab1);
        subTab2 = findViewById(R.id.SubTab2);
        subTab3 = findViewById(R.id.SubTab3);
        navTabMachines = findViewById(R.id.NavTabMachines);
        navTabGetOs = findViewById(R.id.NavTabGetOs);
        navTabConfig = findViewById(R.id.NavTabConfig);
        navIndMachines = findViewById(R.id.NavIndMachines);
        navIndGetOs = findViewById(R.id.NavIndGetOs);
        navIndConfig = findViewById(R.id.NavIndConfig);
        navIconMachines = findViewById(R.id.NavIconMachines);
        navIconGetOs = findViewById(R.id.NavIconGetOs);
        navIconConfig = findViewById(R.id.NavIconConfig);
        navLabelMachines = findViewById(R.id.NavLabelMachines);
        navLabelGetOs = findViewById(R.id.NavLabelGetOs);
        navLabelConfig = findViewById(R.id.NavLabelConfig);

        navTabMachines.setOnClickListener(v -> selectPrimaryTab(machinesSubId));
        navTabGetOs.setOnClickListener(v -> selectPrimaryTab(getOsSubId));
        navTabConfig.setOnClickListener(v -> selectPrimaryTab(configSubId));

        updateBanner = findViewById(R.id.LLUpdateBanner);
        tvUpdateBannerTitle = findViewById(R.id.TVUpdateBannerTitle);
        tvUpdateBannerDetail = findViewById(R.id.TVUpdateBannerDetail);
        btUpdateBannerInstall = findViewById(R.id.BTUpdateBannerInstall);
        View btUpdateBannerDismiss = findViewById(R.id.BTUpdateBannerDismiss);
        if (btUpdateBannerInstall != null) {
            btUpdateBannerInstall.setOnClickListener(v -> VirexonUpdateChecker.getInstance().download(this));
        }
        if (btUpdateBannerDismiss != null) {
            btUpdateBannerDismiss.setOnClickListener(v -> {
                VirexonUpdateChecker.Release r = VirexonUpdateChecker.getInstance().getAvailable();
                if (r != null) {
                    VirexonUpdateChecker.getInstance().dismiss(this, r.version);
                }
            });
        }
        VirexonUpdateChecker.getInstance().addListener(updateBannerListener);
        refreshUpdateBanner();
        getWindow().getDecorView().post(() -> VirexonCrashReporter.offerCrashReport(this));

        setSupportActionBar(findViewById(R.id.Toolbar));
        getSupportFragmentManager().addOnBackStackChangedListener(this::syncHeaderAndNavChrome);
        getSupportFragmentManager().registerFragmentLifecycleCallbacks(
                new FragmentManager.FragmentLifecycleCallbacks() {
                    @Override
                    public void onFragmentViewCreated(@NonNull FragmentManager fm, @NonNull Fragment f, @NonNull View v, @Nullable Bundle savedInstanceState) {
                        if (!editInputControls && fm.getBackStackEntryCount() == 0) {
                            syncRootHeaderTitle();
                        }
                    }
                },
                false);

        saveManager = new SaveManager(this);
        containerManager = new ContainerManager(this);

        Intent intent = getIntent();
        editInputControls = intent.getBooleanExtra("edit_input_controls", false);
        if (editInputControls) {
            selectedProfileId = intent.getIntExtra("selected_profile_id", 0);
            showRootFragment(new InputControlsFragment(selectedProfileId));
            syncHeaderAndNavChrome();
        } else {
            int selectedMenuItemId = intent.getIntExtra("selected_menu_item_id", 0);
            int menuItemId = selectedMenuItemId > 0 ? selectedMenuItemId : R.id.main_menu_windows_vm;
            selectPrimaryTab(menuItemId);

            boolean waitingForPerms = requestAppPermissions();
            if (!waitingForPerms) {
                ImageFsInstaller.installIfNeeded(this, () ->
                        checkForAndInstallAssetContents(() -> {
                            if (!allAccessFilesDialogDismissed
                                    && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                                    && !Environment.isExternalStorageManager()) {
                                showAllFilesAccessDialog();
                            }
                        }));
            }

        }
    }

    /**
     * Scans assets/contents/ for *.wcp bundles and installs any missing entries into /files/contents/<Type>/<verDir>/.
     */
    private void checkForAndInstallAssetContents(@Nullable Runnable onCompletion) {

        Executors.newSingleThreadExecutor().execute(() -> {
            PreloaderDialog spinner = new PreloaderDialog(this);
            boolean spinnerShown = false;

            try {
                // Build a map<type, set<normalizedVersionDir>> to skip already-installed packages.
                Map<String, Set<String>> installed = new HashMap<>();
                File root = ContentsManager.getContentDir(this);

                File[] typeDirs = root.listFiles();
                if (typeDirs != null) {
                    for (File typeDir : typeDirs) {
                        if (!typeDir.isDirectory()) continue;

                        String typeKey = typeDir.getName().toLowerCase();
                        Set<String> vers = new HashSet<>();

                        File[] verDirs = typeDir.listFiles();
                        if (verDirs != null) {
                            for (File verDir : verDirs) {
                                if (!verDir.isDirectory()) continue;
                                String dirName = verDir.getName();

                                // strip duplicated "type-" prefix if present
                                String cleaned = dirName.toLowerCase()
                                        .replace('_', '-');
                                String dupPrefix = typeKey + "-";
                                if (cleaned.startsWith(dupPrefix))
                                    cleaned = cleaned.substring(dupPrefix.length());

                                vers.add(cleaned);
                            }
                        }
                        installed.put(typeKey, vers);
                    }
                }

                // Decide which asset bundles still need installing.
                String[] assetNames = getAssets().list("contents");
                if (assetNames == null) assetNames = new String[0];

                List<String> toInstall = new ArrayList<>();

                for (String asset : assetNames) {
                    if (!asset.endsWith(".wcp")) continue;

                    String base = asset.substring(0, asset.length() - 4);   // strip ".wcp"
                    int sep = Math.min(
                            base.indexOf('-') == -1 ? Integer.MAX_VALUE : base.indexOf('-'),
                            base.indexOf('_') == -1 ? Integer.MAX_VALUE : base.indexOf('_'));
                    if (sep == Integer.MAX_VALUE) continue;                 // malformed

                    String typeKey = base.substring(0, sep).toLowerCase();
                    String verRaw  = base.substring(sep + 1);

                    // normalise version string:
                    //  - lower-case
                    //  - '_' -> '-'
                    //  - optional leading 'v' removed for matching
                    String verNorm = verRaw.toLowerCase().replace('_', '-');
                    String verNoV  = verNorm.startsWith("v") ? verNorm.substring(1) : verNorm;

                    Set<String> vers = installed.get(typeKey);
                    boolean exists = false;
                    if (vers != null) {
                        for (String dir : vers) {
                            // dir already lower-cased & '-' normalised
                            if (dir.equals(verNorm)      ||
                                    dir.equals(verNoV)        ||
                                    dir.startsWith(verNorm + "-") ||
                                    dir.startsWith(verNoV  + "-")) {
                                exists = true;
                                break;
                            }
                        }
                    }

                    if (!exists) toInstall.add(asset);
                }

                if (toInstall.isEmpty()) {
                    if (onCompletion != null) runOnUiThread(onCompletion);
                    return;
                }

                // Install missing bundles.
                ContentsManager cm = new ContentsManager(this);
                File tmpDir = new File(getCacheDir(), "wcp_asset_tmp");
                if (!tmpDir.exists()) tmpDir.mkdirs();

                for (String asset : toInstall) {

                    if (!spinnerShown) {
                        spinnerShown = true;
                        runOnUiThread(() -> spinner.show(R.string.installing_contents));
                    }

                    File tmp = new File(tmpDir, asset);

                    try (InputStream in  = getAssets().open("contents/" + asset);
                         OutputStream out = new FileOutputStream(tmp)) {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                    }

                    ContentsManager.OnInstallFinishedCallback cb =
                            new ContentsManager.OnInstallFinishedCallback() {
                                private boolean first = true;
                                @Override public void onSucceed(ContentProfile p) {
                                    if (first) { first = false; cm.finishInstallContent(p, this); }
                                }
                                @Override public void onFailed(ContentsManager.InstallFailedReason r,
                                                               Exception e) {
                                    Log.e("MainActivity","Install failed for "+asset+" : "+r,e);
                                }
                            };
                    cm.extraContentFile(Uri.fromFile(tmp), cb);
                    tmp.delete();
                }

            } catch (Exception e) {
                Log.e("MainActivity", "Asset-content install error", e);
            } finally {
                final boolean shown = spinnerShown;        // effectively-final snapshot
                runOnUiThread(() -> {
                    if (shown) spinner.close();
                    if (onCompletion != null) onCompletion.run();
                });
            }
        });
    }

    private void showAllFilesAccessDialog() {
        new AlertDialog.Builder(this)
                .setTitle("USB Storage Access")
                .setMessage("In order to grant access to additional storage devices such as USB storage device, the All Files Access permission must be granted. You can leave this disabled, or you can enable it for USB storage support.")
                .setPositiveButton("Okay", (dialog, which) -> {
                    Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                    intent.setData(Uri.parse("package:" + getPackageName()));
                    startActivity(intent);
                    allAccessFilesDialogDismissed = true;
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PERMISSION_WRITE_EXTERNAL_STORAGE_REQUEST_CODE) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                ImageFsInstaller.installIfNeeded(this, () -> {
                    if (!allAccessFilesDialogDismissed
                            && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                            && !Environment.isExternalStorageManager()) {
                        showAllFilesAccessDialog();
                    }
                });
            } else {
                finish();
            }
        }
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        Log.d("WinActivity", "onActivityResult called with requestCode: " + requestCode + " and resultCode: " + resultCode);

        if (saveSettingsDialog != null && saveSettingsDialog.isShowing()) {
            Log.d("WinActivity", "Forwarding result to SaveSettingsDialog");
            saveSettingsDialog.onActivityResult(requestCode, resultCode, data);
        } else if (saveEditDialog != null && saveEditDialog.isShowing()) {
            Log.d("WinActivity", "Forwarding result to SaveEditDialog");
            saveEditDialog.onActivityResult(requestCode, resultCode, data);
        } else {
            Log.d("WinActivity", "No dialog found for request code: " + requestCode);
        }
    }

    private void showSavesFragment() {
        SavesFragment fragment = new SavesFragment();
        getSupportFragmentManager().beginTransaction()
                .replace(R.id.FLFragmentContainer, fragment)
                .commit();
    }

    public void showSaveEditDialog(Save saveToEdit) {
        saveEditDialog = new SaveEditDialog(this, saveManager, containerManager, saveToEdit);

        if (isDarkMode) {
            saveEditDialog.getWindow().setBackgroundDrawableResource(R.drawable.content_dialog_background_dark);
        } else {
            saveEditDialog.getWindow().setBackgroundDrawableResource(R.drawable.content_dialog_background);
        }

        saveEditDialog.show();
    }

    public void onSaveAdded() {
        Fragment currentFragment = getSupportFragmentManager().findFragmentById(R.id.FLFragmentContainer);
        if (currentFragment instanceof SavesFragment) {
            ((SavesFragment) currentFragment).refreshSavesList();
        }
    }

    @Override
    public void onBackPressed() {
        if (editInputControls) {
            finish();
            return;
        }
        FragmentManager fragmentManager = getSupportFragmentManager();
        if (fragmentManager.getBackStackEntryCount() > 0) {
            fragmentManager.popBackStack();
            return;
        }
        if (activeHubTab != HUB_MACHINES) {
            selectPrimaryTab(machinesSubId);
            return;
        }
        finish();
    }

    public void setOpenFileCallback(Callback<Uri> openFileCallback) {
        this.openFileCallback = openFileCallback;
    }

    private boolean requestAppPermissions() {
        boolean hasWritePermission = ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
        boolean hasReadPermission = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
        boolean hasManageStoragePermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager();

        if (hasWritePermission && hasReadPermission && hasManageStoragePermission) {
            return false; // All permissions are granted
        }

        if (!hasWritePermission || !hasReadPermission) {
            String[] permissions = new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE, Manifest.permission.READ_EXTERNAL_STORAGE};
            ActivityCompat.requestPermissions(this, permissions, PERMISSION_WRITE_EXTERNAL_STORAGE_REQUEST_CODE);
        }

        return true; // Permissions are still being requested
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem menuItem) {
        if (menuItem.getItemId() == android.R.id.home) {
            if (editInputControls || getSupportFragmentManager().getBackStackEntryCount() > 0) {
                onBackPressed();
            }
            return true;
        } else if (menuItem.getItemId() == R.id.saves_menu_add) {
            Intent intent = getIntent();
            int editSaveId = intent.getIntExtra("edit_save_id", -1);
            Save saveToEdit = editSaveId >= 0 ? saveManager.getSaveById(editSaveId) : null;

            if (saveToEdit != null) {
                if (saveEditDialog != null && saveEditDialog.isShowing()) {
                    saveEditDialog.dismiss();
                }
                showSaveEditDialog(saveToEdit); // Use the correct method to show SaveEditDialog
            } else {
                saveSettingsDialog = new SaveSettingsDialog(this, saveManager, containerManager);

                if (isDarkMode) {
                    saveSettingsDialog.getWindow().setBackgroundDrawableResource(R.drawable.content_dialog_background_dark);
                } else {
                    saveSettingsDialog.getWindow().setBackgroundDrawableResource(R.drawable.content_dialog_background);
                }

                saveSettingsDialog.show();
            }
            return true;
        } else {
            return super.onOptionsItemSelected(menuItem);
        }
    }

    public void selectPrimaryTab(int menuItemId) {
        FragmentManager fragmentManager = getSupportFragmentManager();
        if (fragmentManager.getBackStackEntryCount() > 0) {
            fragmentManager.popBackStackImmediate(null, FragmentManager.POP_BACK_STACK_INCLUSIVE);
        }

        Fragment subFragment = null;
        switch (menuItemId) {
            case R.id.main_menu_windows_vm:
                activeHubTab = HUB_MACHINES;
                machinesSubId = R.id.main_menu_windows_vm;
                activePrimaryTabId = machinesSubId;
                showRootFragment(new MachinesFragment());
                break;
            case R.id.main_menu_containers:
                activeHubTab = HUB_MACHINES;
                machinesSubId = R.id.main_menu_containers;
                activePrimaryTabId = machinesSubId;
                showRootFragment(new ContainersFragment());
                break;
            case R.id.main_menu_shortcuts:
                activeHubTab = HUB_MACHINES;
                machinesSubId = R.id.main_menu_shortcuts;
                activePrimaryTabId = machinesSubId;
                showRootFragment(new ShortcutsFragment());
                break;
            case TAB_GET_OS_WINDOWS_ID:
                activeHubTab = HUB_GET_OS;
                getOsSubId = TAB_GET_OS_WINDOWS_ID;
                activePrimaryTabId = TAB_GET_OS_WINDOWS_ID;
                showRootFragment(new GetOsFragment());
                break;
            case R.id.main_menu_contents:
                activeHubTab = HUB_GET_OS;
                getOsSubId = R.id.main_menu_contents;
                activePrimaryTabId = getOsSubId;
                showRootFragment(new ContentsFragment());
                break;
            case R.id.main_menu_adrenotools_gpu_drivers:
                activeHubTab = HUB_GET_OS;
                getOsSubId = R.id.main_menu_adrenotools_gpu_drivers;
                activePrimaryTabId = getOsSubId;
                showRootFragment(new AdrenotoolsFragment());
                break;
            case R.id.main_menu_settings:
                activeHubTab = HUB_CONFIG;
                configSubId = R.id.main_menu_settings;
                activePrimaryTabId = configSubId;
                showRootFragment(new SettingsFragment());
                break;
            case TAB_TOOLS_ID:
                activeHubTab = HUB_CONFIG;
                configSubId = TAB_TOOLS_ID;
                activePrimaryTabId = TAB_TOOLS_ID;
                showRootFragment(new ConfigFragment());
                break;
            case R.id.main_menu_input_controls:
                activeHubTab = HUB_CONFIG;
                configSubId = TAB_TOOLS_ID;
                activePrimaryTabId = TAB_TOOLS_ID;
                showRootFragment(new ConfigFragment());
                subFragment = new InputControlsFragment(selectedProfileId);
                break;
            case R.id.main_menu_box_rc:
                activeHubTab = HUB_CONFIG;
                configSubId = TAB_TOOLS_ID;
                activePrimaryTabId = TAB_TOOLS_ID;
                showRootFragment(new ConfigFragment());
                subFragment = new Box86_64RCFragment();
                break;
            case R.id.main_menu_saves:
                activeHubTab = HUB_CONFIG;
                configSubId = TAB_TOOLS_ID;
                activePrimaryTabId = TAB_TOOLS_ID;
                showRootFragment(new ConfigFragment());
                subFragment = new SavesFragment();
                break;
            default:
                activeHubTab = HUB_CONFIG;
                configSubId = TAB_TOOLS_ID;
                activePrimaryTabId = TAB_TOOLS_ID;
                showRootFragment(new ConfigFragment());
                break;
        }
        updateBottomNavSelection();
        syncHeaderAndNavChrome();
        if (subFragment != null) {
            openSubFragment(subFragment);
        }
    }

    public void openVmCreateFromCatalog() {
        FragmentManager fragmentManager = getSupportFragmentManager();
        if (fragmentManager.getBackStackEntryCount() > 0) {
            fragmentManager.popBackStackImmediate(null, FragmentManager.POP_BACK_STACK_INCLUSIVE);
        }
        activeHubTab = HUB_MACHINES;
        machinesSubId = R.id.main_menu_windows_vm;
        activePrimaryTabId = machinesSubId;
        MachinesFragment frag = new MachinesFragment();
        Bundle args = new Bundle();
        args.putBoolean("open_create", true);
        frag.setArguments(args);
        showRootFragment(frag);
        updateBottomNavSelection();
        syncHeaderAndNavChrome();
    }

    public void openSubFragment(Fragment fragment) {
        getSupportFragmentManager().beginTransaction()
                .setCustomAnimations(R.anim.slide_in_up, R.anim.slide_out_down, R.anim.slide_in_down, R.anim.slide_out_up)
                .addToBackStack(null)
                .replace(R.id.FLFragmentContainer, fragment)
                .commit();
    }

    private void showRootFragment(Fragment fragment) {
        getSupportFragmentManager().beginTransaction()
                .setCustomAnimations(R.anim.fade_in, R.anim.fade_out)
                .replace(R.id.FLFragmentContainer, fragment)
                .commit();
    }

    private void syncHeaderAndNavChrome() {
        boolean isSubScreen = editInputControls || getSupportFragmentManager().getBackStackEntryCount() > 0;
        if (bottomNav != null) {
            bottomNav.setVisibility(isSubScreen ? View.GONE : View.VISIBLE);
        }
        if (subTabBar != null) {
            subTabBar.setVisibility(isSubScreen ? View.GONE : View.VISIBLE);
        }
        if (brandBadge != null) {
            brandBadge.setVisibility((!isSubScreen && activeHubTab == HUB_MACHINES) ? View.VISIBLE : View.GONE);
        }
        ActionBar actionBar = getSupportActionBar();
        if (actionBar != null) {
            actionBar.setDisplayHomeAsUpEnabled(isSubScreen);
            if (isSubScreen) {
                actionBar.setHomeAsUpIndicator(R.drawable.icon_action_bar_back);
            } else {
                syncRootHeaderTitle();
            }
        }
    }

    private void syncRootHeaderTitle() {
        ActionBar actionBar = getSupportActionBar();
        if (actionBar == null) return;
        if (activeHubTab == HUB_MACHINES) {
            actionBar.setTitle(R.string.app_name);
        } else if (activeHubTab == HUB_GET_OS) {
            actionBar.setTitle(R.string.tab_get_os);
        } else {
            actionBar.setTitle(R.string.tab_config);
        }
    }

    private void updateBottomNavSelection() {
        applyTabStyle(navIndMachines, navIconMachines, navLabelMachines, activeHubTab == HUB_MACHINES);
        applyTabStyle(navIndGetOs, navIconGetOs, navLabelGetOs, activeHubTab == HUB_GET_OS);
        applyTabStyle(navIndConfig, navIconConfig, navLabelConfig, activeHubTab == HUB_CONFIG);
        updateSubTabBar();
    }

    private void updateSubTabBar() {
        if (subTabBar == null || subTab1 == null || subTab2 == null || subTab3 == null) return;
        if (activeHubTab == HUB_MACHINES) {
            subTab3.setVisibility(View.VISIBLE);
            configureSegment(subTab1, R.string.sub_tab_vm, R.id.main_menu_windows_vm, activePrimaryTabId == R.id.main_menu_windows_vm);
            configureSegment(subTab2, R.string.sub_tab_containers, R.id.main_menu_containers, activePrimaryTabId == R.id.main_menu_containers);
            configureSegment(subTab3, R.string.sub_tab_shortcuts, R.id.main_menu_shortcuts, activePrimaryTabId == R.id.main_menu_shortcuts);
        } else if (activeHubTab == HUB_GET_OS) {
            subTab3.setVisibility(View.VISIBLE);
            configureSegment(subTab1, R.string.sub_tab_windows, TAB_GET_OS_WINDOWS_ID, activePrimaryTabId == TAB_GET_OS_WINDOWS_ID);
            configureSegment(subTab2, R.string.sub_tab_packages, R.id.main_menu_contents, activePrimaryTabId == R.id.main_menu_contents);
            configureSegment(subTab3, R.string.sub_tab_drivers, R.id.main_menu_adrenotools_gpu_drivers, activePrimaryTabId == R.id.main_menu_adrenotools_gpu_drivers);
        } else {
            subTab3.setVisibility(View.GONE);
            configureSegment(subTab1, R.string.sub_tab_tools, TAB_TOOLS_ID, activePrimaryTabId == TAB_TOOLS_ID);
            configureSegment(subTab2, R.string.sub_tab_settings, R.id.main_menu_settings, activePrimaryTabId == R.id.main_menu_settings);
        }
    }

    private void configureSegment(TextView view, int labelRes, int targetMenuId, boolean selected) {
        view.setText(labelRes);
        view.setBackgroundResource(selected ? R.drawable.suite_segmented_active : 0);
        view.setTextColor(getColor(selected ? R.color.suite_text_primary : R.color.suite_text_muted));
        view.setOnClickListener(v -> {
            if (activePrimaryTabId != targetMenuId) {
                selectPrimaryTab(targetMenuId);
            }
        });
    }

    private void applyTabStyle(View indicator, ImageView icon, TextView label, boolean selected) {
        if (indicator != null) {
            indicator.setVisibility(selected ? View.VISIBLE : View.INVISIBLE);
        }
        int color = getColor(selected ? R.color.suite_accent_bright : R.color.suite_text_subtle);
        if (icon != null) {
            icon.setColorFilter(color);
        }
        if (label != null) {
            label.setTextColor(color);
        }
    }

    public void showAboutDialog() {
        ContentDialog dialog = new ContentDialog(this, R.layout.about_dialog);
        dialog.findViewById(R.id.LLBottomBar).setVisibility(View.GONE);

        if (isDarkMode) {
            dialog.getWindow().setBackgroundDrawableResource(R.drawable.content_dialog_background_dark);
        } else {
            dialog.getWindow().setBackgroundDrawableResource(R.drawable.content_dialog_background);
        }

        try {
            final PackageInfo pInfo = getPackageManager().getPackageInfo(getPackageName(), 0);

            TextView tvWebpage = dialog.findViewById(R.id.TVWebpage);
            tvWebpage.setText(Html.fromHtml("Kryvanta Virexon (dev.kryvanta.virexon) - AGPL-3.0-or-later", Html.FROM_HTML_MODE_LEGACY));

            ((TextView) dialog.findViewById(R.id.TVAppVersion)).setText(getString(R.string.version) + " " + pInfo.versionName);

            String creditsAndThirdPartyAppsHTML = String.join("<br />",
                    "Wine / Proton",
                    "FEXCore",
                    "Box64",
                    "Mesa Turnip",
                    "DXVK",
                    "VKD3D-Proton",
                    "D8VK"
            );

            TextView tvCreditsAndThirdPartyApps = dialog.findViewById(R.id.TVCreditsAndThirdPartyApps);
            tvCreditsAndThirdPartyApps.setText(Html.fromHtml(creditsAndThirdPartyAppsHTML, Html.FROM_HTML_MODE_LEGACY));
            tvCreditsAndThirdPartyApps.setMovementMethod(LinkMovementMethod.getInstance());
        } catch (PackageManager.NameNotFoundException e) {
            e.printStackTrace();
        }

        dialog.show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        VirexonUpdateChecker.getInstance().checkIfDue(this);
        refreshUpdateBanner();
    }

    private void refreshUpdateBanner() {
        if (updateBanner == null) return;
        VirexonUpdateChecker checker = VirexonUpdateChecker.getInstance();
        VirexonUpdateChecker.Release release = checker.getAvailable();
        if (release == null || release.version.equals(checker.getDismissedVersion())) {
            updateBanner.setVisibility(View.GONE);
            return;
        }
        updateBanner.setVisibility(View.VISIBLE);
        tvUpdateBannerTitle.setText(getString(R.string.update_available, release.version));
        String stepText = checker.getStepText(this);
        tvUpdateBannerDetail.setText(stepText != null
                ? stepText
                : getString(R.string.update_banner_detail, checker.getCurrentVersion()));
        if (btUpdateBannerInstall != null) {
            btUpdateBannerInstall.setEnabled(!checker.isBusyInstalling());
        }
    }

    @Override
    protected void onDestroy() {
        VirexonUpdateChecker.getInstance().removeListener(updateBannerListener);
        VirexonPrivilegeManager.release();
        super.onDestroy();
    }
}
