// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package com.winlator.cmod;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.winlator.cmod.core.AppUtils;
import com.winlator.cmod.core.VirexonSessionService;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

import dev.kryvanta.virexon.VirexonTelemetry;
import dev.kryvanta.virexon.display.ExternalDisplayHelper;
import dev.kryvanta.virexon.display.VirexonVmPresentation;
import dev.kryvanta.virexon.display.VmSurfaceRenderer;
import dev.kryvanta.virexon.vm.QemuProcessRunner;
import dev.kryvanta.virexon.vm.QemuQmpClient;
import dev.kryvanta.virexon.vm.QemuRuntimeInstaller;
import dev.kryvanta.virexon.vm.RfbVncClient;
import dev.kryvanta.virexon.vm.VirexonVirtualizationProbe;
import dev.kryvanta.virexon.vm.VmLaptopWebServer;
import dev.kryvanta.virexon.vm.VmPulseAudioBridge;
import dev.kryvanta.virexon.vm.VmUriPathResolver;
import dev.kryvanta.virexon.vm.VmWebDavServer;
import dev.kryvanta.virexon.vm.WindowsVmConfig;
import dev.kryvanta.virexon.vm.WindowsVmManager;

/**
 * Fullscreen VM viewport rendering QEMU AArch64 VNC output and forwarding touch/IME input.
 */
public class VirexonVmDisplayActivity extends AppCompatActivity implements SurfaceHolder.Callback {

    public static final String EXTRA_VM_ID = "vm_id";

    private SurfaceView surfaceView;
    private View bootOverlay;
    private ProgressBar bootProgress;
    private TextView tvBootStatus;
    private TextView tvBootSubstatus;
    private TextView tvAccelStatus;
    private TextView btTouchMode;
    private TextView btDisplayOut;
    private View llQuickBar;
    private View btShowBar;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ExecutorService jpegEncoder = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "VirexonJpegEncoder");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean jpegInFlight = new AtomicBoolean(false);
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);
    private final Paint drawPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

    private WindowsVmManager vmManager;
    private WindowsVmConfig vmConfig;
    private volatile VirexonVirtualizationProbe.AccelMode resolvedMode;
    private volatile QemuProcessRunner qemuRunner;
    private volatile RfbVncClient vncClient;
    private volatile VmPulseAudioBridge pulseAudioBridge;
    private volatile VmWebDavServer webDavServer;
    private volatile VmLaptopWebServer laptopWebServer;
    private volatile long lastJpegFrameAtMs = 0L;
    private volatile boolean vmPaused = false;
    private volatile String pendingIsoDevice = QemuQmpClient.DEVICE_CD0;

    private final ActivityResultLauncher<String[]> isoSwapLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) {
                    String path = VmUriPathResolver.resolveLocalPath(this, uri);
                    if (path == null || path.isEmpty()) {
                        Toast.makeText(this, R.string.vm_iso_path_fallback_hint, Toast.LENGTH_LONG).show();
                        return;
                    }
                    final String devId = pendingIsoDevice;
                    sendQmpAsync("ISO Swap", qmp -> {
                        qmp.changeMedia(devId, path);
                        if (QemuQmpClient.DEVICE_CD0.equals(devId)) {
                            vmConfig.isoPath = path;
                        } else {
                            vmConfig.secondaryIsoPath = path;
                        }
                        vmManager.saveVm(vmConfig);
                    }, getString(R.string.vm_qmp_iso_swapped, new File(path).getName()));
                }
            });
    private DisplayManager.DisplayListener displayListener;
    private volatile VirexonVmPresentation externalPresentation;
    private volatile boolean externalDisplayEnabled = true;

    private final Handler telemetryHandler = new Handler(Looper.getMainLooper());
    private volatile int activeFbWidth = 0;
    private volatile int activeFbHeight = 0;
    private final Runnable telemetryTick = new Runnable() {
        @Override
        public void run() {
            if (shuttingDown.get()) return;
            updateTelemetryBadge();
            telemetryHandler.postDelayed(this, 3000L);
        }
    };

    private volatile boolean surfaceReady = false;
    private volatile boolean directTouchMode = false;
    private Bitmap framebufferBitmap;
    private int fbWidth = 0;
    private int fbHeight = 0;
    private final Rect srcRect = new Rect();
    private final RectF dstRect = new RectF();
    private final Object renderLock = new Object();

    private float cursorX = 400f;
    private float cursorY = 300f;
    private float lastTouchX = 0f;
    private float lastTouchY = 0f;
    private float downTouchX = 0f;
    private float downTouchY = 0f;
    private long downTimeMs = 0L;
    private boolean twoFingerTracking = false;
    private float twoFingerLastY = 0f;
    private long twoFingerDownMs = 0L;
    private boolean twoFingerScrolled = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        setContentView(R.layout.virexon_vm_display_activity);

        surfaceView = findViewById(R.id.SVVmDisplay);
        bootOverlay = findViewById(R.id.LLVmBootOverlay);
        bootProgress = findViewById(R.id.PBVmBoot);
        tvBootStatus = findViewById(R.id.TVVmBootStatus);
        tvBootSubstatus = findViewById(R.id.TVVmBootSubstatus);
        tvAccelStatus = findViewById(R.id.TVVmAccelStatus);
        btTouchMode = findViewById(R.id.BTVmTouchMode);
        btDisplayOut = findViewById(R.id.BTVmDisplayOut);
        llQuickBar = findViewById(R.id.LLVmQuickBar);
        btShowBar = findViewById(R.id.BTVmShowBar);

        surfaceView.getHolder().addCallback(this);
        setupQuickBar();
        setupTouchInput();
        setupExternalDisplayTracking();

        String vmId = getIntent().getStringExtra(EXTRA_VM_ID);
        if (vmId == null || vmId.trim().isEmpty()) {
            finish();
            return;
        }

        vmManager = new WindowsVmManager(this);
        vmConfig = vmManager.loadVm(vmId);
        if (vmConfig == null) {
            Toast.makeText(this, "VM config not found", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        launchVmAsync();
    }

    private void setupQuickBar() {
        View btKeyboard = findViewById(R.id.BTVmKeyboard);
        View btKeys = findViewById(R.id.BTVmKeys);
        View btHide = findViewById(R.id.BTVmHideBar);
        View btStop = findViewById(R.id.BTVmStop);

        btKeyboard.setOnClickListener(v -> {
            surfaceView.requestFocus();
            AppUtils.showKeyboard(this);
        });

        btTouchMode.setOnClickListener(v -> {
            directTouchMode = !directTouchMode;
            btTouchMode.setText(directTouchMode
                    ? getString(R.string.quick_direct_touch)
                    : getString(R.string.quick_touchpad));
        });

        if (btDisplayOut != null) {
            btDisplayOut.setOnClickListener(v -> showDisplayOutputDialog());
        }
        updateDisplayOutButton();

        btKeys.setOnClickListener(v -> showVmControlCenter());

        btHide.setOnClickListener(v -> {
            llQuickBar.setVisibility(View.GONE);
            btShowBar.setVisibility(View.VISIBLE);
        });
        btShowBar.setOnClickListener(v -> {
            btShowBar.setVisibility(View.GONE);
            llQuickBar.setVisibility(View.VISIBLE);
        });
        btStop.setOnClickListener(v -> confirmStopDialog());
    }

    private void confirmStopDialog() {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(R.string.vm_stop_dialog_title)
                .setMessage(R.string.vm_stop_dialog_msg)
                .setPositiveButton(R.string.vm_qmp_acpi_shutdown, (d, w) -> triggerAcpiShutdown())
                .setNeutralButton(R.string.vm_force_power_off, (d, w) -> stopAndFinish())
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void triggerAcpiShutdown() {
        sendQmpAsync("ACPI Shutdown", QemuQmpClient::systemPowerdown, getString(R.string.vm_qmp_acpi_sent));
        runOnUiThread(() -> {
            tvBootStatus.setText(R.string.vm_qmp_acpi_shutdown);
            tvBootSubstatus.setText(R.string.vm_qmp_acpi_sent);
            telemetryHandler.postDelayed(() -> {
                if (!shuttingDown.get() && !isFinishing()) {
                    Toast.makeText(this, R.string.vm_qmp_acpi_waiting, Toast.LENGTH_SHORT).show();
                }
            }, 6000L);
        });
    }

    private void showVmControlCenter() {
        final java.util.List<String> labels = new java.util.ArrayList<>();
        final java.util.List<Runnable> actions = new java.util.ArrayList<>();

        labels.add(getString(R.string.vm_ctrl_shortcut_keys));
        actions.add(this::showShortcutKeysDialog);

        labels.add(getString(R.string.vm_paste_clipboard));
        actions.add(() -> {
            String clip = readAndroidClipboardText();
            if (clip != null && !clip.isEmpty() && vncClient != null) {
                vncClient.sendClientCutText(clip);
                Toast.makeText(this, R.string.vm_clipboard_sent, Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, R.string.vm_clipboard_empty, Toast.LENGTH_SHORT).show();
            }
        });

        boolean laptopOn = laptopWebServer != null && laptopWebServer.isRunning();
        labels.add(getString(laptopOn ? R.string.vm_laptop_mode_stop : R.string.vm_laptop_mode));
        actions.add(this::toggleLaptopModeServer);

        if (webDavServer != null && webDavServer.getPort() > 0) {
            labels.add("WebDAV: " + webDavServer.getGuestUrl());
            actions.add(() -> {
                String url = webDavServer.getGuestUrl();
                writeAndroidClipboardText(url);
                if (vncClient != null) vncClient.sendClientCutText(url);
                Toast.makeText(this, getString(R.string.vm_webdav_hint, url), Toast.LENGTH_LONG).show();
            });
        }

        if (pulseAudioBridge != null) {
            labels.add(getString(pulseAudioBridge.isMuted() ? R.string.vm_audio_unmute : R.string.vm_audio_mute));
            actions.add(() -> {
                boolean nextMute = !pulseAudioBridge.isMuted();
                executeSafe(() -> {
                    pulseAudioBridge.setMuted(nextMute);
                    runOnUiThread(() -> Toast.makeText(this,
                            nextMute ? R.string.vm_audio_muted_toast : R.string.vm_audio_unmuted_toast,
                            Toast.LENGTH_SHORT).show());
                });
            });
        }

        Display ext = ExternalDisplayHelper.findExternalDisplay(this);
        if (ext != null) {
            labels.add(getString(externalDisplayEnabled ? R.string.vm_external_disable : R.string.vm_external_enable));
            actions.add(() -> {
                externalDisplayEnabled = !externalDisplayEnabled;
                syncExternalPresentation();
            });
        }

        if (qemuRunner != null) {
            String cd0Name = (vmConfig.isoPath != null && !vmConfig.isoPath.trim().isEmpty())
                    ? new File(vmConfig.isoPath.trim()).getName() : "Empty";
            String cd1Name = (vmConfig.secondaryIsoPath != null && !vmConfig.secondaryIsoPath.trim().isEmpty())
                    ? new File(vmConfig.secondaryIsoPath.trim()).getName() : "Empty";

            labels.add(getString(vmPaused ? R.string.vm_qmp_resume : R.string.vm_qmp_pause));
            actions.add(() -> togglePauseResume(!vmPaused));

            labels.add(getString(R.string.vm_qmp_swap_cd0, cd0Name));
            actions.add(() -> {
                pendingIsoDevice = QemuQmpClient.DEVICE_CD0;
                isoSwapLauncher.launch(new String[]{"*/*"});
            });

            labels.add(getString(R.string.vm_qmp_eject_cd0));
            actions.add(() -> ejectDrive(QemuQmpClient.DEVICE_CD0));

            labels.add(getString(R.string.vm_qmp_swap_cd1, cd1Name));
            actions.add(() -> {
                pendingIsoDevice = QemuQmpClient.DEVICE_CD1;
                isoSwapLauncher.launch(new String[]{"*/*"});
            });

            labels.add(getString(R.string.vm_qmp_eject_cd1));
            actions.add(() -> ejectDrive(QemuQmpClient.DEVICE_CD1));

            labels.add(getString(R.string.vm_qmp_acpi_shutdown));
            actions.add(this::triggerAcpiShutdown);

            labels.add(getString(R.string.vm_qmp_reset));
            actions.add(() -> sendQmpAsync("System Reset", QemuQmpClient::systemReset, getString(R.string.vm_qmp_reset_sent)));
        }

        labels.add(getString(R.string.vm_view_qemu_log));
        actions.add(this::showQemuLogDialog);

        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(R.string.vm_ctrl_center_title)
                .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void showShortcutKeysDialog() {
        final String[] keyLabels = {
                "Esc",
                "F2 (UEFI Setup)",
                "F12 (Boot Menu)",
                "Enter",
                "Tab",
                "Win (Super)",
                "Ctrl + Alt + Del",
                "Shift + F10 (CMD WinPE)",
                "Alt + Tab",
                "Alt + F4",
                "Ctrl + Shift + Esc",
                getString(R.string.vm_right_click)
        };
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(R.string.vm_ctrl_shortcut_keys)
                .setItems(keyLabels, (d, which) -> {
                    if (vncClient == null) return;
                    switch (which) {
                        case 0: vncClient.tapKey(0xff1b); break;
                        case 1: vncClient.tapKey(0xffbf); break;
                        case 2: vncClient.tapKey(0xffc9); break;
                        case 3: vncClient.tapKey(0xff0d); break;
                        case 4: vncClient.tapKey(0xff09); break;
                        case 5: vncClient.tapKey(0xffeb); break;
                        case 6: vncClient.sendKeyCombo(new int[]{0xffe3, 0xffe9, 0xffff}); break;
                        case 7: vncClient.sendKeyCombo(new int[]{0xffe1, 0xffc7}); break;
                        case 8: vncClient.sendKeyCombo(new int[]{0xffe9, 0xff09}); break;
                        case 9: vncClient.sendKeyCombo(new int[]{0xffe9, 0xffc1}); break;
                        case 10: vncClient.sendKeyCombo(new int[]{0xffe3, 0xffe1, 0xff1b}); break;
                        case 11: vncClient.sendRightClick(Math.round(cursorX), Math.round(cursorY)); break;
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void togglePauseResume(boolean toPause) {
        sendQmpAsync("Pause/Resume", qmp -> {
            if (toPause) qmp.pauseVm();
            else qmp.resumeVm();
            vmPaused = toPause;
            runOnUiThread(this::updateTelemetryBadge);
        }, getString(toPause ? R.string.vm_qmp_paused_toast : R.string.vm_qmp_resumed_toast));
    }

    private void ejectDrive(String devId) {
        sendQmpAsync("Eject ISO", qmp -> {
            qmp.ejectMedia(devId);
            if (QemuQmpClient.DEVICE_CD0.equals(devId)) {
                vmConfig.isoPath = "";
            } else {
                vmConfig.secondaryIsoPath = "";
            }
            vmManager.saveVm(vmConfig);
        }, getString(R.string.vm_qmp_ejected_toast));
    }

    private interface QmpAction {
        void run(QemuQmpClient client) throws Exception;
    }

    private void sendQmpAsync(String label, QmpAction action, String successMessage) {
        if (qemuRunner == null) return;
        final int port = qemuRunner.getQmpPort();
        executeSafe(() -> {
            try {
                action.run(new QemuQmpClient(port));
                runOnUiThread(() -> Toast.makeText(this, successMessage, Toast.LENGTH_SHORT).show());
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(this, label + " QMP: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        });
    }

    private void executeSafe(Runnable task) {
        if (shuttingDown.get() || executor.isShutdown()) return;
        try {
            executor.execute(task);
        } catch (RejectedExecutionException ignored) {
        }
    }

    private void showQemuLogDialog() {
        String logText = qemuRunner != null
                ? QemuProcessRunner.readLogTail(qemuRunner.getLogFile(), 5000)
                : "";
        if (logText.isEmpty()) {
            logText = "(empty)";
        }
        String paLog = pulseAudioBridge != null
                ? QemuProcessRunner.readLogTail(pulseAudioBridge.getLogFile(), 2000)
                : "";
        if (!paLog.isEmpty()) {
            logText = logText + "\n\n--- PulseAudio Log ---\n" + paLog;
        }
        TextView tv = new TextView(this);
        tv.setText(logText);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(11f);
        tv.setPadding(24, 18, 24, 18);
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("QEMU Log")
                .setView(sv)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private void setupTouchInput() {
        surfaceView.setOnGenericMotionListener((v, event) -> {
            if (vncClient == null || fbWidth <= 0 || fbHeight <= 0) {
                return false;
            }
            if (!event.isFromSource(InputDevice.SOURCE_MOUSE)) {
                return false;
            }
            int gx = mapViewXToGuest(event.getX());
            int gy = mapViewYToGuest(event.getY());
            cursorX = gx;
            cursorY = gy;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_SCROLL) {
                float vScroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
                if (vScroll != 0f) {
                    vncClient.sendScrollEvent(gx, gy, vScroll > 0f);
                }
                return true;
            }
            if (action == MotionEvent.ACTION_HOVER_MOVE
                    || action == MotionEvent.ACTION_BUTTON_PRESS
                    || action == MotionEvent.ACTION_BUTTON_RELEASE) {
                vncClient.sendPointerEvent(toRfbButtonMask(event.getButtonState()), gx, gy);
                return true;
            }
            return false;
        });

        surfaceView.setOnTouchListener((v, event) -> {
            if (vncClient == null || fbWidth <= 0 || fbHeight <= 0) {
                return false;
            }
            int action = event.getActionMasked();
            if (event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE) {
                int gx = mapViewXToGuest(event.getX());
                int gy = mapViewYToGuest(event.getY());
                cursorX = gx;
                cursorY = gy;
                vncClient.sendPointerEvent(toRfbButtonMask(event.getButtonState()), gx, gy);
                return true;
            }
            if (directTouchMode) {
                float sx = event.getX();
                float sy = event.getY();
                int gx = mapViewXToGuest(sx);
                int gy = mapViewYToGuest(sy);
                cursorX = gx;
                cursorY = gy;
                if (action == MotionEvent.ACTION_DOWN) {
                    vncClient.sendPointerEvent(1, gx, gy);
                } else if (action == MotionEvent.ACTION_MOVE) {
                    vncClient.sendPointerEvent(1, gx, gy);
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    vncClient.sendPointerEvent(0, gx, gy);
                }
                return true;
            }

            if (action == MotionEvent.ACTION_POINTER_DOWN && event.getPointerCount() == 2) {
                twoFingerTracking = true;
                twoFingerScrolled = false;
                twoFingerDownMs = System.currentTimeMillis();
                twoFingerLastY = (event.getY(0) + event.getY(1)) * 0.5f;
                return true;
            }
            if (twoFingerTracking) {
                if (action == MotionEvent.ACTION_MOVE && event.getPointerCount() >= 2) {
                    float avgY = (event.getY(0) + event.getY(1)) * 0.5f;
                    float dy = avgY - twoFingerLastY;
                    if (Math.abs(dy) >= 24f) {
                        twoFingerScrolled = true;
                        twoFingerLastY = avgY;
                        vncClient.sendScrollEvent(Math.round(cursorX), Math.round(cursorY), dy > 0f);
                    }
                    return true;
                }
                if (action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    if (!twoFingerScrolled && System.currentTimeMillis() - twoFingerDownMs < 350L) {
                        vncClient.sendRightClick(Math.round(cursorX), Math.round(cursorY));
                    }
                    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL || event.getPointerCount() <= 1) {
                        twoFingerTracking = false;
                    }
                    return true;
                }
            }

            if (action == MotionEvent.ACTION_DOWN) {
                lastTouchX = event.getX();
                lastTouchY = event.getY();
                downTouchX = lastTouchX;
                downTouchY = lastTouchY;
                downTimeMs = System.currentTimeMillis();
            } else if (action == MotionEvent.ACTION_MOVE) {
                float dx = (event.getX() - lastTouchX) * 1.4f;
                float dy = (event.getY() - lastTouchY) * 1.4f;
                lastTouchX = event.getX();
                lastTouchY = event.getY();
                cursorX = Math.max(0, Math.min(fbWidth - 1, cursorX + dx));
                cursorY = Math.max(0, Math.min(fbHeight - 1, cursorY + dy));
                vncClient.sendPointerEvent(0, Math.round(cursorX), Math.round(cursorY));
            } else if (action == MotionEvent.ACTION_UP) {
                double totalDist = Math.hypot(event.getX() - downTouchX, event.getY() - downTouchY);
                long elapsed = System.currentTimeMillis() - downTimeMs;
                if (totalDist < 16.0 && elapsed < 350L) {
                    int gx = Math.round(cursorX);
                    int gy = Math.round(cursorY);
                    vncClient.sendPointerEvent(1, gx, gy);
                    vncClient.sendPointerEvent(0, gx, gy);
                }
            }
            return true;
        });
    }

    private static int toRfbButtonMask(int buttonState) {
        int mask = 0;
        if ((buttonState & MotionEvent.BUTTON_PRIMARY) != 0) mask |= 1;
        if ((buttonState & MotionEvent.BUTTON_TERTIARY) != 0) mask |= 2;
        if ((buttonState & MotionEvent.BUTTON_SECONDARY) != 0) mask |= 4;
        return mask;
    }

    private String readAndroidClipboardText() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()) return null;
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return null;
        CharSequence cs = clip.getItemAt(0).coerceToText(this);
        return cs != null ? cs.toString() : null;
    }

    private void writeAndroidClipboardText(String text) {
        if (text == null || text.isEmpty()) return;
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("Virexon VM", text));
        }
    }

    private int mapViewXToGuest(float vx) {
        if (dstRect.width() <= 0f) return Math.round(cursorX);
        float norm = (vx - dstRect.left) / dstRect.width();
        return Math.max(0, Math.min(fbWidth - 1, Math.round(norm * fbWidth)));
    }

    private int mapViewYToGuest(float vy) {
        if (dstRect.height() <= 0f) return Math.round(cursorY);
        float norm = (vy - dstRect.top) / dstRect.height();
        return Math.max(0, Math.min(fbHeight - 1, Math.round(norm * fbHeight)));
    }

    private final Runnable stopRequestedCallback = this::stopAndFinish;

    private void launchVmAsync() {
        executeSafe(() -> {
            try {
                runOnUiThread(() -> {
                    tvBootStatus.setText(getString(R.string.vm_probing_runtime));
                    tvBootSubstatus.setText(vmConfig.name);
                });

                QemuRuntimeInstaller.installIfNeeded(this, msg ->
                        runOnUiThread(() -> tvBootSubstatus.setText(msg)));
                if (shuttingDown.get()) return;

                VirexonVirtualizationProbe.ProbeResult probe = VirexonVirtualizationProbe.probe();
                if (shuttingDown.get()) return;
                resolvedMode = VirexonVirtualizationProbe.resolveMode(probe, vmConfig.accelPreference);

                runOnUiThread(() -> {
                    tvAccelStatus.setText(shortAccelBadge(resolvedMode));
                    tvBootStatus.setText(getString(R.string.vm_booting_uefi));
                    tvBootSubstatus.setText(resolvedMode.displayLabel + " - " + vmConfig.ramMb + " MB - " + vmConfig.cpuCores + " CPU");
                });

                VirexonSessionService.onStopRequested = stopRequestedCallback;
                VirexonSessionService.start(
                        this,
                        vmConfig.name,
                        resolvedMode.displayLabel,
                        VirexonVmDisplayActivity.class.getName()
                );

                if (vmConfig.enableNetwork) {
                    File shareRoot = (vmConfig.sharedFolderPath != null && !vmConfig.sharedFolderPath.trim().isEmpty())
                            ? new File(vmConfig.sharedFolderPath.trim())
                            : new File(getFilesDir(), "shared");
                    try {
                        if (!shareRoot.exists()) {
                            shareRoot.mkdirs();
                        }
                        if (shareRoot.isDirectory()) {
                            webDavServer = new VmWebDavServer(shareRoot);
                            webDavServer.start();
                        }
                    } catch (Exception e) {
                        webDavServer = null;
                        Log.w("VirexonVmDisplay", "WebDAV server start failed", e);
                        runOnUiThread(() -> Toast.makeText(this, "WebDAV error: " + e.getMessage(), Toast.LENGTH_SHORT).show());
                    }
                }

                vmManager.ensureAutounattendIso(vmConfig);
                qemuRunner = new QemuProcessRunner(this, vmConfig, resolvedMode, vmManager.getVmDir(vmConfig.id));
                if (vmConfig.enableAudio) {
                    pulseAudioBridge = new VmPulseAudioBridge(this, vmManager.getVmDir(vmConfig.id));
                    if (pulseAudioBridge.start()) {
                        qemuRunner.setAudioSocketPath(pulseAudioBridge.getSocketPath());
                    } else {
                        String paErr = pulseAudioBridge.getLastError();
                        Log.w("VirexonVmDisplay", "PulseAudio VM bridge failed: " + paErr);
                        runOnUiThread(() -> Toast.makeText(this, "VM Audio disabled: " + paErr, Toast.LENGTH_SHORT).show());
                    }
                }
                qemuRunner.start(new QemuProcessRunner.Listener() {
                    @Override
                    public void onLogLine(String line) {
                        if (bootOverlay.getVisibility() == View.VISIBLE && line != null && !line.trim().isEmpty()) {
                            runOnUiThread(() -> tvBootSubstatus.setText(line.trim()));
                        }
                    }

                    @Override
                    public void onExited(int exitCode) {
                        if (shuttingDown.get()) return;
                        String tail = QemuProcessRunner.readLogTail(qemuRunner.getLogFile(), 800);
                        runOnUiThread(() -> showVmExitError(exitCode, tail));
                    }
                });

                vncClient = new RfbVncClient("127.0.0.1", vmConfig.vncPort, new RfbVncClient.FrameListener() {
                    @Override
                    public void onConnected(int width, int height, String desktopName) {
                        activeFbWidth = width;
                        activeFbHeight = height;
                        runOnUiThread(() -> {
                            bootOverlay.setVisibility(View.GONE);
                            updateTelemetryBadge();
                            telemetryHandler.removeCallbacks(telemetryTick);
                            telemetryHandler.postDelayed(telemetryTick, 3000L);
                        });
                    }

                    @Override
                    public void onFramebufferUpdated(int[] pixels, int width, int height) {
                        renderFrame(pixels, width, height);
                    }

                    @Override
                    public void onServerClipboard(String text) {
                        runOnUiThread(() -> writeAndroidClipboardText(text));
                    }

                    @Override
                    public void onDisconnected(String reason) {
                        if (!shuttingDown.get()) {
                            runOnUiThread(() -> {
                                tvBootStatus.setText(R.string.vm_disconnected);
                                tvBootSubstatus.setText(reason);
                                bootOverlay.setVisibility(View.VISIBLE);
                            });
                        }
                    }
                });
                if (shuttingDown.get()) return;
                vncClient.startAsync();
            } catch (Exception e) {
                if (!shuttingDown.get()) {
                    runOnUiThread(() -> showVmExitError(-1, e.getMessage() != null ? e.getMessage() : e.toString()));
                }
            }
        });
    }

    private String shortAccelBadge(VirexonVirtualizationProbe.AccelMode mode) {
        if (mode == null) return "QEMU";
        switch (mode) {
            case KVM_NATIVE:
            case KVM_ROOT:
                return "KVM";
            case TCG_ROOT_BOOST:
                return "TCG Root";
            case TCG_NON_ROOT:
            default:
                return "TCG";
        }
    }

    private void renderFrame(int[] pixels, int width, int height) {
        if (shuttingDown.get() || width <= 0 || height <= 0) return;
        synchronized (renderLock) {
            if (framebufferBitmap == null || fbWidth != width || fbHeight != height) {
                if (framebufferBitmap != null && !framebufferBitmap.isRecycled()) {
                    framebufferBitmap.recycle();
                }
                framebufferBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                fbWidth = width;
                fbHeight = height;
                activeFbWidth = width;
                activeFbHeight = height;
                runOnUiThread(() -> {
                    bootOverlay.setVisibility(View.GONE);
                    updateTelemetryBadge();
                });
            }
            framebufferBitmap.setPixels(pixels, 0, width, 0, 0, width, height);
            if (surfaceReady) {
                drawBitmapToSurface();
            }
            VirexonVmPresentation pres = externalPresentation;
            if (pres != null && pres.isSurfaceReady()) {
                pres.drawBitmap(framebufferBitmap, drawPaint);
            }
            VmLaptopWebServer web = laptopWebServer;
            if (web != null && web.hasActiveStreams() && !jpegEncoder.isShutdown()) {
                long nowMs = System.currentTimeMillis();
                if (nowMs - lastJpegFrameAtMs >= 50L && jpegInFlight.compareAndSet(false, true)) {
                    lastJpegFrameAtMs = nowMs;
                    final Bitmap snapshot = framebufferBitmap.copy(Bitmap.Config.ARGB_8888, false);
                    final int fbW = width;
                    final int fbH = height;
                    try {
                        jpegEncoder.execute(() -> {
                            try {
                                if (snapshot != null && !snapshot.isRecycled()) {
                                    ByteArrayOutputStream jpegOut = new ByteArrayOutputStream(64 * 1024);
                                    snapshot.compress(Bitmap.CompressFormat.JPEG, 75, jpegOut);
                                    web.offerJpegFrame(jpegOut.toByteArray(), fbW, fbH);
                                }
                            } catch (Exception ignored) {
                            } finally {
                                if (snapshot != null && !snapshot.isRecycled()) {
                                    snapshot.recycle();
                                }
                                jpegInFlight.set(false);
                            }
                        });
                    } catch (RejectedExecutionException rejected) {
                        if (snapshot != null && !snapshot.isRecycled()) {
                            snapshot.recycle();
                        }
                        jpegInFlight.set(false);
                    }
                }
            }
        }
    }

    private void toggleLaptopModeServer() {
        if (laptopWebServer != null && laptopWebServer.isRunning()) {
            laptopWebServer.stop();
            laptopWebServer = null;
            updateDisplayOutButton();
            Toast.makeText(this, R.string.vm_laptop_mode_stop, Toast.LENGTH_SHORT).show();
            return;
        }
        String davUrl = (webDavServer != null && webDavServer.getPort() > 0) ? webDavServer.getGuestUrl() : "";
        VmLaptopWebServer server = new VmLaptopWebServer(new VmLaptopWebServer.InputBridge() {
            @Override
            public void onPointer(int mask, int x, int y) {
                if (vncClient != null) vncClient.sendPointerEvent(mask, x, y);
            }

            @Override
            public void onScroll(int x, int y, boolean scrollUp) {
                if (vncClient != null) vncClient.sendScrollEvent(x, y, scrollUp);
            }

            @Override
            public void onKey(boolean down, int keysym) {
                if (vncClient != null) vncClient.sendKeyEvent(down, keysym);
            }

            @Override
            public void onClipboard(String text) {
                if (vncClient != null) vncClient.sendClientCutText(text);
            }
        }, davUrl);
        server.setPowerBridge(new VmLaptopWebServer.PowerBridge() {
            @Override
            public void onAcpiShutdown() {
                triggerAcpiShutdown();
            }

            @Override
            public void onPauseResume(boolean pause) {
                togglePauseResume(pause);
            }

            @Override
            public void onReset() {
                sendQmpAsync("System Reset", QemuQmpClient::systemReset, getString(R.string.vm_qmp_reset_sent));
            }
        });
        try {
            server.start();
            laptopWebServer = server;
            updateDisplayOutButton();
            String authUrl = server.getAuthenticatedLanUrl();
            String pin = server.getPairingPin();
            int port = server.getPort();
            String msg = getString(R.string.vm_laptop_mode_pin_info, server.getLanUrl(), pin, port);
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(R.string.vm_laptop_mode)
                    .setMessage(msg)
                    .setNegativeButton(R.string.ok, null)
                    .setNeutralButton("ADB Forward", (d, w) -> writeAndroidClipboardText("adb forward tcp:" + port + " tcp:" + port))
                    .setPositiveButton(R.string.copy, (d, w) -> writeAndroidClipboardText(authUrl))
                    .show();
        } catch (Exception e) {
            Log.w("VirexonVmDisplay", "Laptop Mode failed", e);
            Toast.makeText(this, "Laptop Mode error: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void showDisplayOutputDialog() {
        final Display ext = ExternalDisplayHelper.findExternalDisplay(this);
        final java.util.List<String> labels = new java.util.ArrayList<>();
        final java.util.List<Runnable> actions = new java.util.ArrayList<>();

        String title;
        if (ext != null) {
            title = ExternalDisplayHelper.describeDisplay(ext);
            labels.add(getString(externalDisplayEnabled ? R.string.vm_external_disable : R.string.vm_external_enable));
            actions.add(() -> {
                externalDisplayEnabled = !externalDisplayEnabled;
                syncExternalPresentation();
            });

            if (vmConfig != null) {
                labels.add(getString(R.string.vm_external_launch_direct));
                actions.add(() -> {
                    Intent intent = new Intent(this, VirexonVmDisplayActivity.class);
                    intent.putExtra(EXTRA_VM_ID, vmConfig.id);
                    ExternalDisplayHelper.launchActivityOnDisplayWithFallback(this, intent, ext.getDisplayId(), () ->
                            Toast.makeText(this, getString(R.string.vm_external_failed, "Activity display launch denied"), Toast.LENGTH_LONG).show());
                });
            }
        } else {
            title = getString(R.string.vm_external_none_title);
        }

        boolean laptopOn = laptopWebServer != null && laptopWebServer.isRunning();
        labels.add(getString(laptopOn ? R.string.vm_laptop_mode_stop : R.string.vm_laptop_mode));
        actions.add(this::toggleLaptopModeServer);

        AlertDialog.Builder builder = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title)
                .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .setNegativeButton(R.string.cancel, null);
        if (ext == null) {
            Toast.makeText(this, R.string.vm_external_none_hint, Toast.LENGTH_SHORT).show();
        }
        builder.show();
    }

    private void updateDisplayOutButton() {
        if (btDisplayOut == null) return;
        boolean laptopOn = laptopWebServer != null && laptopWebServer.isRunning();
        boolean extActive = (externalPresentation != null) || laptopOn;
        btDisplayOut.setBackgroundResource(extActive ? R.drawable.monolith_pill_ready : R.drawable.monolith_item_bg);
        btDisplayOut.setTextColor(getColor(extActive ? R.color.monolith_success : R.color.monolith_text_primary));
    }

    private void setupExternalDisplayTracking() {
        displayListener = ExternalDisplayHelper.registerListener(this, () -> runOnUiThread(this::syncExternalPresentation));
        syncExternalPresentation();
    }

    private void syncExternalPresentation() {
        if (shuttingDown.get() || isFinishing() || isDestroyed()) return;
        Display ext = externalDisplayEnabled ? ExternalDisplayHelper.findExternalDisplay(this) : null;
        if (ext == null) {
            dismissExternalPresentation();
            updateDisplayOutButton();
            return;
        }
        if (externalPresentation != null && externalPresentation.getDisplay() != null
                && externalPresentation.getDisplay().getDisplayId() == ext.getDisplayId()) {
            updateDisplayOutButton();
            return;
        }
        dismissExternalPresentation();
        externalPresentation = new VirexonVmPresentation(this, ext, () -> {
            synchronized (renderLock) {
                VirexonVmPresentation pres = externalPresentation;
                if (pres != null && framebufferBitmap != null) {
                    pres.drawBitmap(framebufferBitmap, drawPaint);
                }
            }
        });
        try {
            externalPresentation.show();
        } catch (Exception e) {
            Log.w("VirexonVmDisplay", "Presentation show failed", e);
            externalPresentation = null;
            String err = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            Toast.makeText(this, getString(R.string.vm_external_failed, err), Toast.LENGTH_LONG).show();
        }
        updateDisplayOutButton();
    }

    private void dismissExternalPresentation() {
        if (externalPresentation != null) {
            try {
                externalPresentation.dismiss();
            } catch (Exception ignored) {
            }
            externalPresentation = null;
        }
    }

    private void drawBitmapToSurface() {
        if (!surfaceReady || surfaceView == null) return;
        VmSurfaceRenderer.drawFit(surfaceView.getHolder(), framebufferBitmap, drawPaint, srcRect, dstRect);
    }

    private void showVmExitError(int exitCode, String logTail) {
        if (isFinishing() || isDestroyed()) return;
        bootProgress.setVisibility(View.GONE);
        bootOverlay.setVisibility(View.VISIBLE);
        tvBootStatus.setText("QEMU exited (" + exitCode + ")");
        tvBootSubstatus.setText(logTail == null || logTail.isEmpty() ? "Check QEMU log" : logTail);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP) {
            stopAndFinish();
            return true;
        }
        if (vncClient != null) {
            if (event.getAction() == KeyEvent.ACTION_MULTIPLE && event.getCharacters() != null) {
                String chars = event.getCharacters();
                for (int i = 0; i < chars.length(); i++) {
                    char c = chars.charAt(i);
                    if (c >= 0x20 && c <= 0x7e) {
                        vncClient.tapKey(c);
                    }
                }
                return true;
            }
            int keysym = RfbVncClient.androidKeyToKeysym(event);
            if (keysym > 0) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    vncClient.sendKeyEvent(true, keysym);
                    return true;
                } else if (event.getAction() == KeyEvent.ACTION_UP) {
                    vncClient.sendKeyEvent(false, keysym);
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void surfaceCreated(@NonNull SurfaceHolder holder) {
        surfaceReady = true;
        synchronized (renderLock) {
            drawBitmapToSurface();
        }
    }

    @Override
    public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {
        synchronized (renderLock) {
            drawBitmapToSurface();
        }
    }

    @Override
    public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
        surfaceReady = false;
    }

    private void stopRuntimeComponents() {
        VmLaptopWebServer web = laptopWebServer;
        if (web != null) web.stop();
        VmWebDavServer dav = webDavServer;
        if (dav != null) dav.stop();
        RfbVncClient vnc = vncClient;
        if (vnc != null) vnc.close();
        QemuProcessRunner runner = qemuRunner;
        if (runner != null) runner.stop();
        VmPulseAudioBridge pa = pulseAudioBridge;
        if (pa != null) pa.stop();
    }

    private void stopAndFinish() {
        if (!shuttingDown.compareAndSet(false, true)) {
            return;
        }
        telemetryHandler.removeCallbacksAndMessages(null);
        if (VirexonSessionService.onStopRequested == stopRequestedCallback) {
            VirexonSessionService.onStopRequested = null;
        }
        VirexonSessionService.stop(this);
        jpegEncoder.shutdownNow();
        executor.shutdownNow();
        Thread t = new Thread(this::stopRuntimeComponents, "VirexonVmStop");
        t.setDaemon(true);
        t.start();
        finish();
    }

    private void updateTelemetryBadge() {
        if (tvAccelStatus == null) return;
        VirexonTelemetry.Snapshot snap = VirexonTelemetry.sample(this);
        String badge = VirexonTelemetry.formatVmBadge(
                shortAccelBadge(resolvedMode),
                activeFbWidth,
                activeFbHeight,
                snap
        );
        if (vmPaused) {
            badge = "[PAUSED] " + badge;
        }
        tvAccelStatus.setText(badge);
        if (vmPaused) {
            tvAccelStatus.setTextColor(Color.parseColor("#F59E0B"));
        } else if (snap.thermalLevel == VirexonTelemetry.ThermalLevel.HOT) {
            tvAccelStatus.setTextColor(Color.parseColor("#EF4444"));
        } else if (snap.thermalLevel == VirexonTelemetry.ThermalLevel.WARM) {
            tvAccelStatus.setTextColor(Color.parseColor("#F59E0B"));
        } else {
            tvAccelStatus.setTextColor(getResources().getColor(R.color.monolith_success, null));
        }
    }

    @Override
    protected void onDestroy() {
        telemetryHandler.removeCallbacksAndMessages(null);
        if (shuttingDown.compareAndSet(false, true)) {
            if (VirexonSessionService.onStopRequested == stopRequestedCallback) {
                VirexonSessionService.onStopRequested = null;
            }
            VirexonSessionService.stop(this);
            stopRuntimeComponents();
        }
        if (surfaceView != null) {
            surfaceView.getHolder().removeCallback(this);
        }
        synchronized (renderLock) {
            if (framebufferBitmap != null && !framebufferBitmap.isRecycled()) {
                framebufferBitmap.recycle();
            }
            framebufferBitmap = null;
        }
        dismissExternalPresentation();
        ExternalDisplayHelper.unregisterListener(this, displayListener);
        displayListener = null;
        jpegEncoder.shutdownNow();
        executor.shutdownNow();
        super.onDestroy();
    }
}
