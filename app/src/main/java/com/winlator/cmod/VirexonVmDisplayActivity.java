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
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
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
import dev.kryvanta.virexon.display.VmExternalTrackpadView;
import dev.kryvanta.virexon.display.VmSurfaceRenderer;
import dev.kryvanta.virexon.ui.SuiteTheme;
import dev.kryvanta.virexon.vm.QemuProcessRunner;
import dev.kryvanta.virexon.vm.QemuQmpClient;
import dev.kryvanta.virexon.vm.QemuRuntimeInstaller;
import dev.kryvanta.virexon.vm.RfbVncClient;
import dev.kryvanta.virexon.vm.VirexonVirtualizationProbe;
import dev.kryvanta.virexon.vm.VmH264Encoder;
import dev.kryvanta.virexon.vm.VmLaptopWebServer;
import dev.kryvanta.virexon.vm.VmMdnsAdvertiser;
import dev.kryvanta.virexon.vm.VmPulseAudioBridge;
import dev.kryvanta.virexon.vm.VmQrCode;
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
    private View llExternalTrackpad;
    private TextView tvTrackpadDisplay;
    private VmExternalTrackpadView vmTrackpadView;
    private int trackpadButtonMask = 0;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ExecutorService renderExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(() -> {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);
            } catch (Throwable ignored) {
            }
            r.run();
        }, "VirexonVmPresenter");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService jpegEncoder = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "VirexonJpegEncoder");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean renderScheduled = new AtomicBoolean(false);
    private final AtomicBoolean localUseHardwareCanvas = new AtomicBoolean(true);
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
    private volatile VmMdnsAdvertiser mdnsAdvertiser;
    private volatile VmH264Encoder h264Encoder;
    private final Object h264Lock = new Object();
    private volatile boolean h264ForceSubmit = false;
    private volatile long lastH264SubmitAtMs = 0L;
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
    private volatile int fbWidth = 0;
    private volatile int fbHeight = 0;
    private final Rect srcRect = new Rect();
    private final RectF dstRect = new RectF();
    private final Object pixelLock = new Object();
    private final Object bitmapLock = new Object();
    private int[] latestPixels = new int[0];
    private int latestWidth = 0;
    private int latestHeight = 0;
    private int dirtyMinX = Integer.MAX_VALUE;
    private int dirtyMinY = Integer.MAX_VALUE;
    private int dirtyMaxX = 0;
    private int dirtyMaxY = 0;
    private boolean hasDirtyPixels = false;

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
        if (ExternalDisplayHelper.getCurrentDisplayId(this) != Display.DEFAULT_DISPLAY) {
            ExternalDisplayHelper.applyOptimalDisplayMode(getWindow(), ExternalDisplayHelper.resolveWindowDisplay(this));
        }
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
        llExternalTrackpad = findViewById(R.id.LLVmExternalTrackpad);
        tvTrackpadDisplay = findViewById(R.id.TVVmTrackpadDisplay);
        vmTrackpadView = findViewById(R.id.VTVmTrackpad);

        surfaceView.getHolder().setFormat(PixelFormat.OPAQUE);
        surfaceView.getHolder().addCallback(this);
        setupQuickBar();
        setupTouchInput();
        setupExternalTrackpadPanel();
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

    @SuppressWarnings("ClickableViewAccessibility")
    private void setupExternalTrackpadPanel() {
        View btTrackpadKeyboard = findViewById(R.id.BTVmTrackpadKeyboard);
        if (btTrackpadKeyboard != null) {
            btTrackpadKeyboard.setOnClickListener(v -> {
                surfaceView.requestFocus();
                AppUtils.showKeyboard(this);
            });
        }
        View btUsePhoneScreen = findViewById(R.id.BTVmTrackpadPhoneScreen);
        if (btUsePhoneScreen != null) {
            btUsePhoneScreen.setOnClickListener(v -> {
                externalDisplayEnabled = false;
                syncExternalPresentation();
            });
        }
        if (vmTrackpadView != null) {
            vmTrackpadView.setTrackpadListener(new VmExternalTrackpadView.TrackpadListener() {
                @Override
                public void onRelativeMove(float dx, float dy) {
                    if (vncClient == null || fbWidth <= 0 || fbHeight <= 0) return;
                    cursorX = Math.max(0f, Math.min(Math.max(0, fbWidth - 1), cursorX + dx));
                    cursorY = Math.max(0f, Math.min(Math.max(0, fbHeight - 1), cursorY + dy));
                    vncClient.sendPointerEvent(trackpadButtonMask, Math.round(cursorX), Math.round(cursorY));
                }

                @Override
                public void onLeftClick() {
                    if (vncClient == null || fbWidth <= 0 || fbHeight <= 0) return;
                    int gx = Math.round(cursorX);
                    int gy = Math.round(cursorY);
                    vncClient.sendPointerEvent(trackpadButtonMask | 1, gx, gy);
                    vncClient.sendPointerEvent(trackpadButtonMask & ~1, gx, gy);
                }

                @Override
                public void onRightClick() {
                    if (vncClient == null || fbWidth <= 0 || fbHeight <= 0) return;
                    vncClient.sendRightClick(Math.round(cursorX), Math.round(cursorY));
                }

                @Override
                public void onScroll(boolean scrollUp) {
                    if (vncClient == null || fbWidth <= 0 || fbHeight <= 0) return;
                    vncClient.sendScrollEvent(Math.round(cursorX), Math.round(cursorY), scrollUp);
                }

                @Override
                public void onDragStateChanged(boolean dragging) {
                    if (dragging) {
                        trackpadButtonMask |= 1;
                    } else {
                        trackpadButtonMask &= ~1;
                    }
                    if (vncClient != null && fbWidth > 0 && fbHeight > 0) {
                        vncClient.sendPointerEvent(trackpadButtonMask, Math.round(cursorX), Math.round(cursorY));
                    }
                }

                @Override
                public boolean onHardwareMouse(MotionEvent event) {
                    return forwardTrackpadHardwareMouse(event);
                }
            });
        }

        bindTrackpadMouseButton(findViewById(R.id.BTVmTrackpadLeft), 1);
        bindTrackpadMouseButton(findViewById(R.id.BTVmTrackpadMiddle), 2);
        bindTrackpadMouseButton(findViewById(R.id.BTVmTrackpadRight), 4);
    }

    @SuppressWarnings("ClickableViewAccessibility")
    private void bindTrackpadMouseButton(View button, int rfbMaskBit) {
        if (button == null) return;
        button.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                v.setPressed(true);
                v.setBackgroundResource(R.drawable.suite_primary_btn_bg);
                trackpadButtonMask |= rfbMaskBit;
                if (vncClient != null && fbWidth > 0 && fbHeight > 0) {
                    vncClient.sendPointerEvent(trackpadButtonMask, Math.round(cursorX), Math.round(cursorY));
                }
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                v.setPressed(false);
                v.setBackgroundResource(R.drawable.suite_item_bg);
                trackpadButtonMask &= ~rfbMaskBit;
                if (vncClient != null && fbWidth > 0 && fbHeight > 0) {
                    vncClient.sendPointerEvent(trackpadButtonMask, Math.round(cursorX), Math.round(cursorY));
                }
                return true;
            }
            return false;
        });
    }

    private boolean forwardTrackpadHardwareMouse(MotionEvent event) {
        if (vncClient == null || fbWidth <= 0 || fbHeight <= 0 || vmTrackpadView == null) {
            return false;
        }
        if (!event.isFromSource(InputDevice.SOURCE_MOUSE) && event.getToolType(0) != MotionEvent.TOOL_TYPE_MOUSE) {
            return false;
        }
        int vw = Math.max(1, vmTrackpadView.getWidth());
        int vh = Math.max(1, vmTrackpadView.getHeight());
        int gx = Math.max(0, Math.min(fbWidth - 1, Math.round((event.getX() / vw) * fbWidth)));
        int gy = Math.max(0, Math.min(fbHeight - 1, Math.round((event.getY() / vh) * fbHeight)));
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
                || action == MotionEvent.ACTION_BUTTON_RELEASE
                || action == MotionEvent.ACTION_DOWN
                || action == MotionEvent.ACTION_MOVE
                || action == MotionEvent.ACTION_UP) {
            vncClient.sendPointerEvent(toRfbButtonMask(event.getButtonState()), gx, gy);
            return true;
        }
        return false;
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
                        renderFrame(pixels, width, height, 0, 0, width, height);
                    }

                    @Override
                    public void onFramebufferUpdated(int[] pixels, int width, int height, int dirtyX, int dirtyY, int dirtyW, int dirtyH) {
                        renderFrame(pixels, width, height, dirtyX, dirtyY, dirtyW, dirtyH);
                    }

                    @Override
                    public void onServerClipboard(String text) {
                        runOnUiThread(() -> writeAndroidClipboardText(text));
                        VmLaptopWebServer web = laptopWebServer;
                        if (web != null) {
                            web.broadcastServerClipboard(text);
                        }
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

    private void renderFrame(int[] pixels, int width, int height, int dirtyX, int dirtyY, int dirtyW, int dirtyH) {
        if (shuttingDown.get() || pixels == null || width <= 0 || height <= 0) return;
        int needed = width * height;
        if (pixels.length < needed) return;
        synchronized (pixelLock) {
            boolean resized = latestWidth != width || latestHeight != height || latestPixels.length != needed;
            if (resized) {
                latestPixels = new int[needed];
                latestWidth = width;
                latestHeight = height;
                System.arraycopy(pixels, 0, latestPixels, 0, needed);
                dirtyMinX = 0;
                dirtyMinY = 0;
                dirtyMaxX = width;
                dirtyMaxY = height;
                hasDirtyPixels = true;
            } else {
                int cx = Math.max(0, Math.min(width - 1, dirtyX));
                int cy = Math.max(0, Math.min(height - 1, dirtyY));
                int cw = Math.max(0, Math.min(width - cx, dirtyW));
                int ch = Math.max(0, Math.min(height - cy, dirtyH));
                if (cw <= 0 || ch <= 0) return;
                if (cx == 0 && cw == width) {
                    System.arraycopy(pixels, cy * width, latestPixels, cy * width, ch * width);
                } else {
                    for (int row = 0; row < ch; row++) {
                        int off = (cy + row) * width + cx;
                        System.arraycopy(pixels, off, latestPixels, off, cw);
                    }
                }
                if (!hasDirtyPixels) {
                    dirtyMinX = cx;
                    dirtyMinY = cy;
                    dirtyMaxX = cx + cw;
                    dirtyMaxY = cy + ch;
                    hasDirtyPixels = true;
                } else {
                    dirtyMinX = Math.min(dirtyMinX, cx);
                    dirtyMinY = Math.min(dirtyMinY, cy);
                    dirtyMaxX = Math.max(dirtyMaxX, cx + cw);
                    dirtyMaxY = Math.max(dirtyMaxY, cy + ch);
                }
            }
        }
        requestPresent();
    }

    private void requestPresent() {
        if (shuttingDown.get() || renderExecutor.isShutdown()) return;
        if (renderScheduled.compareAndSet(false, true)) {
            try {
                renderExecutor.execute(this::presentLatestFrame);
            } catch (RejectedExecutionException ignored) {
                renderScheduled.set(false);
            }
        }
    }

    private void presentLatestFrame() {
        while (!shuttingDown.get() && renderScheduled.getAndSet(false)) {
            VirexonVmPresentation pres = externalPresentation;
            boolean extReady = pres != null && pres.isSurfaceReady();
            long nowMs = System.currentTimeMillis();
            boolean drawLocal = surfaceReady && surfaceView != null && !extReady;

            boolean notifyResized = false;
            int notifyW = 0;
            int notifyH = 0;

            synchronized (bitmapLock) {
                synchronized (pixelLock) {
                    if (latestWidth > 0 && latestHeight > 0 && latestPixels.length >= latestWidth * latestHeight) {
                        boolean resized = framebufferBitmap == null
                                || framebufferBitmap.isRecycled()
                                || fbWidth != latestWidth
                                || fbHeight != latestHeight;
                        if (resized) {
                            if (framebufferBitmap != null && !framebufferBitmap.isRecycled()) {
                                framebufferBitmap.recycle();
                            }
                            framebufferBitmap = Bitmap.createBitmap(latestWidth, latestHeight, Bitmap.Config.ARGB_8888);
                            framebufferBitmap.setHasAlpha(false);
                            fbWidth = latestWidth;
                            fbHeight = latestHeight;
                            activeFbWidth = latestWidth;
                            activeFbHeight = latestHeight;
                            if (!RfbVncClient.blitArgbToBitmap(
                                    latestPixels, latestWidth, latestHeight,
                                    0, 0, latestWidth, latestHeight, framebufferBitmap)) {
                                framebufferBitmap.setPixels(latestPixels, 0, latestWidth, 0, 0, latestWidth, latestHeight);
                            }
                            hasDirtyPixels = false;
                            dirtyMinX = Integer.MAX_VALUE;
                            dirtyMinY = Integer.MAX_VALUE;
                            dirtyMaxX = 0;
                            dirtyMaxY = 0;
                            notifyResized = true;
                            notifyW = latestWidth;
                            notifyH = latestHeight;
                        } else if (hasDirtyPixels) {
                            int cx = Math.max(0, Math.min(latestWidth - 1, dirtyMinX));
                            int cy = Math.max(0, Math.min(latestHeight - 1, dirtyMinY));
                            int cw = Math.max(0, Math.min(latestWidth, dirtyMaxX) - cx);
                            int ch = Math.max(0, Math.min(latestHeight, dirtyMaxY) - cy);
                            if (cw > 0 && ch > 0) {
                                if (!RfbVncClient.blitArgbToBitmap(
                                        latestPixels, latestWidth, latestHeight,
                                        cx, cy, cw, ch, framebufferBitmap)) {
                                    framebufferBitmap.setPixels(latestPixels, cy * latestWidth + cx, latestWidth, cx, cy, cw, ch);
                                }
                            }
                            hasDirtyPixels = false;
                            dirtyMinX = Integer.MAX_VALUE;
                            dirtyMinY = Integer.MAX_VALUE;
                            dirtyMaxX = 0;
                            dirtyMaxY = 0;
                        }
                    }
                }

                if (framebufferBitmap == null || framebufferBitmap.isRecycled()) {
                    continue;
                }
                if (notifyResized) {
                    VmLaptopWebServer webResize = laptopWebServer;
                    if (webResize != null) {
                        webResize.notifyFramebufferSize(notifyW, notifyH);
                    }
                    runOnUiThread(() -> {
                        if (!shuttingDown.get()) {
                            bootOverlay.setVisibility(View.GONE);
                            updateTelemetryBadge();
                        }
                    });
                }
                if (extReady) {
                    pres.drawBitmap(framebufferBitmap, drawPaint);
                }
                if (drawLocal) {
                    drawBitmapToSurface();
                }

                VmLaptopWebServer web = laptopWebServer;
                if (web != null && web.hasActiveH264Streams()) {
                    boolean forced = h264ForceSubmit;
                    if (forced || nowMs - lastH264SubmitAtMs >= 16L) {
                        h264ForceSubmit = false;
                        lastH264SubmitAtMs = nowMs;
                        submitBitmapToH264(web, framebufferBitmap, fbWidth, fbHeight, forced);
                    }
                } else if (h264Encoder != null) {
                    stopH264Encoder();
                }

                if (web != null && web.hasActiveMjpegStreams() && !jpegEncoder.isShutdown()) {
                    if (nowMs - lastJpegFrameAtMs >= 50L && jpegInFlight.compareAndSet(false, true)) {
                        lastJpegFrameAtMs = nowMs;
                        final Bitmap snapshot = framebufferBitmap.copy(Bitmap.Config.ARGB_8888, false);
                        final int fbW = fbWidth;
                        final int fbH = fbHeight;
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
    }

    private void stopMdnsAdvertiser() {
        VmMdnsAdvertiser mdns = mdnsAdvertiser;
        mdnsAdvertiser = null;
        if (mdns != null) {
            mdns.stop();
        }
    }

    private void toggleLaptopModeServer() {
        if (laptopWebServer != null && laptopWebServer.isRunning()) {
            VmPulseAudioBridge pa = pulseAudioBridge;
            if (pa != null) {
                pa.stopWebAudioTap();
            }
            stopMdnsAdvertiser();
            laptopWebServer.stop();
            laptopWebServer = null;
            stopH264Encoder();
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
        server.setAssets(getAssets());
        server.notifyFramebufferSize(fbWidth, fbHeight);
        server.setH264StreamListener(new VmLaptopWebServer.H264StreamListener() {
            @Override
            public void onH264ClientsChanged(int count) {
                if (count > 0) {
                    h264ForceSubmit = true;
                }
                VmPulseAudioBridge pa = pulseAudioBridge;
                if (pa != null) {
                    if (count > 0) {
                        pa.startWebAudioTap((pcm, len) -> {
                            VmLaptopWebServer web = laptopWebServer;
                            if (web != null) {
                                web.broadcastAudioPacket(pcm, len, 44100, 2);
                            }
                        });
                    } else {
                        pa.stopWebAudioTap();
                    }
                }
                requestPresent();
            }

            @Override
            public void onKeyFrameRequested() {
                h264ForceSubmit = true;
                synchronized (h264Lock) {
                    if (h264Encoder != null) {
                        h264Encoder.requestKeyFrame();
                    }
                }
                requestPresent();
            }
        });
        try {
            server.start();
            laptopWebServer = server;
            int port = server.getPort();
            stopMdnsAdvertiser();
            VmMdnsAdvertiser mdns = new VmMdnsAdvertiser(this);
            mdns.start(port);
            mdnsAdvertiser = mdns;
            updateDisplayOutButton();
            String authUrl = server.getAuthenticatedLanUrl();
            String pin = server.getPairingPin();
            String msg = getString(R.string.vm_laptop_mode_pin_info, server.getLanUrl(), pin, port);
            float density = getResources().getDisplayMetrics().density;
            int pad = Math.round(16f * density);
            LinearLayout content = new LinearLayout(this);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setGravity(Gravity.CENTER_HORIZONTAL);
            content.setPadding(pad, Math.round(12f * density), pad, Math.round(6f * density));

            int qrBoxPx = Math.round(180f * density);
            Bitmap qrBitmap = VmQrCode.renderBitmap(authUrl, qrBoxPx);
            if (qrBitmap != null) {
                ImageView qrView = new ImageView(this);
                qrView.setImageBitmap(qrBitmap);
                qrView.setAdjustViewBounds(true);
                int qrPad = Math.round(8f * density);
                qrView.setPadding(qrPad, qrPad, qrPad, qrPad);
                qrView.setBackgroundColor(Color.WHITE);
                LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(qrBoxPx, qrBoxPx);
                qrLp.bottomMargin = Math.round(8f * density);
                content.addView(qrView, qrLp);

                TextView hintView = new TextView(this);
                hintView.setText(R.string.vm_laptop_qr_hint);
                hintView.setTextSize(12f);
                hintView.setGravity(Gravity.CENTER);
                hintView.setTextColor(getColor(R.color.suite_text_muted));
                LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                hintLp.bottomMargin = Math.round(12f * density);
                content.addView(hintView, hintLp);
            }

            TextView msgView = new TextView(this);
            msgView.setText(msg);
            msgView.setTextSize(14f);
            msgView.setTextColor(getColor(R.color.suite_text_primary));
            content.addView(msgView, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(R.string.vm_laptop_mode)
                    .setView(content)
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
        boolean presActive = externalPresentation != null;
        boolean extActive = presActive || laptopOn;
        btDisplayOut.setBackgroundResource(extActive ? R.drawable.suite_pill_ready : R.drawable.suite_item_bg);
        btDisplayOut.setTextColor(getColor(extActive ? R.color.suite_success : R.color.suite_text_primary));
        if (btTouchMode != null) {
            btTouchMode.setVisibility(presActive ? View.GONE : View.VISIBLE);
        }
        if (llExternalTrackpad != null) {
            llExternalTrackpad.setVisibility(presActive ? View.VISIBLE : View.GONE);
        }
        if (presActive && tvTrackpadDisplay != null && externalPresentation != null) {
            tvTrackpadDisplay.setText(ExternalDisplayHelper.describeDisplay(externalPresentation.getDisplay()));
        }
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
        externalPresentation = new VirexonVmPresentation(this, ext, this::requestPresent);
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
        boolean wasActive = externalPresentation != null;
        if (externalPresentation != null) {
            try {
                externalPresentation.dismiss();
            } catch (Exception ignored) {
            }
            externalPresentation = null;
        }
        if (vmTrackpadView != null) {
            vmTrackpadView.resetGestureState();
        }
        if (trackpadButtonMask != 0) {
            trackpadButtonMask = 0;
            if (vncClient != null && fbWidth > 0 && fbHeight > 0) {
                vncClient.sendPointerEvent(0, Math.round(cursorX), Math.round(cursorY));
            }
        }
        if (wasActive) {
            requestPresent();
        }
    }

    private void drawBitmapToSurface() {
        if (!surfaceReady || surfaceView == null) return;
        VmSurfaceRenderer.drawFit(
                surfaceView.getHolder(),
                framebufferBitmap,
                drawPaint,
                srcRect,
                dstRect,
                localUseHardwareCanvas
        );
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
        requestPresent();
    }

    @Override
    public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {
        requestPresent();
    }

    @Override
    public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
        surfaceReady = false;
    }

    private void submitBitmapToH264(
            VmLaptopWebServer web,
            Bitmap bitmap,
            int srcW,
            int srcH,
            boolean forceKeyFrame
    ) {
        synchronized (h264Lock) {
            if (shuttingDown.get() || !web.isRunning() || !web.hasActiveH264Streams()) {
                return;
            }
            if (h264Encoder != null && (h264Encoder.getSrcWidth() != srcW || h264Encoder.getSrcHeight() != srcH)) {
                h264Encoder.stop();
                h264Encoder = null;
            }
            if (h264Encoder == null) {
                try {
                    h264Encoder = new VmH264Encoder(srcW, srcH, web::broadcastH264Packet);
                } catch (Exception e) {
                    Log.w("VirexonVmDisplay", "H.264 encoder unavailable", e);
                    return;
                }
            }
            h264Encoder.submitBitmap(bitmap, drawPaint);
            if (forceKeyFrame) {
                h264Encoder.requestKeyFrame();
            }
        }
    }

    private void stopH264Encoder() {
        synchronized (h264Lock) {
            if (h264Encoder != null) {
                h264Encoder.stop();
                h264Encoder = null;
            }
        }
    }

    private void stopRuntimeComponents() {
        stopMdnsAdvertiser();
        VmLaptopWebServer web = laptopWebServer;
        if (web != null) web.stop();
        stopH264Encoder();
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
        renderExecutor.shutdownNow();
        stopH264Encoder();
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
            tvAccelStatus.setTextColor(SuiteTheme.WARN);
        } else if (snap.thermalLevel == VirexonTelemetry.ThermalLevel.HOT) {
            tvAccelStatus.setTextColor(SuiteTheme.ERROR);
        } else if (snap.thermalLevel == VirexonTelemetry.ThermalLevel.WARM) {
            tvAccelStatus.setTextColor(SuiteTheme.WARN);
        } else {
            tvAccelStatus.setTextColor(getResources().getColor(R.color.suite_success, null));
        }
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        RfbVncClient vnc = vncClient;
        if (vnc != null && level >= TRIM_MEMORY_RUNNING_LOW) {
            vnc.trimBuffers();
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
        synchronized (bitmapLock) {
            if (framebufferBitmap != null && !framebufferBitmap.isRecycled()) {
                framebufferBitmap.recycle();
            }
            framebufferBitmap = null;
        }
        synchronized (pixelLock) {
            latestPixels = new int[0];
            latestWidth = 0;
            latestHeight = 0;
            hasDirtyPixels = false;
        }
        dismissExternalPresentation();
        ExternalDisplayHelper.unregisterListener(this, displayListener);
        displayListener = null;
        renderExecutor.shutdownNow();
        stopH264Encoder();
        jpegEncoder.shutdownNow();
        executor.shutdownNow();
        super.onDestroy();
    }
}
