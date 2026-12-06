// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package com.winlator.cmod;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.view.Display;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.winlator.cmod.core.AppUtils;
import com.winlator.cmod.core.VirexonSessionService;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import dev.kryvanta.virexon.display.ExternalDisplayHelper;
import dev.kryvanta.virexon.display.VirexonVmPresentation;
import dev.kryvanta.virexon.display.VmSurfaceRenderer;
import dev.kryvanta.virexon.vm.QemuProcessRunner;
import dev.kryvanta.virexon.vm.QemuRuntimeInstaller;
import dev.kryvanta.virexon.vm.RfbVncClient;
import dev.kryvanta.virexon.vm.VirexonVirtualizationProbe;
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
    private View llQuickBar;
    private View btShowBar;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);
    private final Paint drawPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

    private WindowsVmManager vmManager;
    private WindowsVmConfig vmConfig;
    private VirexonVirtualizationProbe.AccelMode resolvedMode;
    private QemuProcessRunner qemuRunner;
    private RfbVncClient vncClient;
    private DisplayManager.DisplayListener displayListener;
    private VirexonVmPresentation externalPresentation;
    private volatile boolean externalDisplayEnabled = true;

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

        btKeys.setOnClickListener(this::showSpecialKeysMenu);

        btHide.setOnClickListener(v -> {
            llQuickBar.setVisibility(View.GONE);
            btShowBar.setVisibility(View.VISIBLE);
        });
        btShowBar.setOnClickListener(v -> {
            btShowBar.setVisibility(View.GONE);
            llQuickBar.setVisibility(View.VISIBLE);
        });
        btStop.setOnClickListener(v -> stopAndFinish());
    }

    private void showSpecialKeysMenu(View anchor) {
        PopupMenu popup = new PopupMenu(this, anchor);
        popup.getMenu().add(0, 1, 0, "Esc");
        popup.getMenu().add(0, 2, 1, "F2 (UEFI Setup)");
        popup.getMenu().add(0, 3, 2, "F12 (Boot Menu)");
        popup.getMenu().add(0, 4, 3, "Enter");
        popup.getMenu().add(0, 5, 4, "Tab");
        popup.getMenu().add(0, 6, 5, "Win (Super)");
        popup.getMenu().add(0, 7, 6, "Ctrl + Alt + Del");
        popup.getMenu().add(0, 9, 7, "Shift + F10 (CMD WinPE)");
        popup.getMenu().add(0, 10, 8, "Alt + Tab");
        popup.getMenu().add(0, 11, 9, "Alt + F4");
        popup.getMenu().add(0, 12, 10, "Ctrl + Shift + Esc");
        Display ext = ExternalDisplayHelper.findExternalDisplay(this);
        if (ext != null) {
            popup.getMenu().add(0, 13, 11, getString(externalDisplayEnabled
                    ? R.string.vm_external_disable : R.string.vm_external_enable));
        }
        popup.getMenu().add(0, 8, 12, getString(R.string.vm_view_qemu_log));
        popup.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 8) {
                showQemuLogDialog();
                return true;
            }
            if (item.getItemId() == 13) {
                externalDisplayEnabled = !externalDisplayEnabled;
                syncExternalPresentation();
                return true;
            }
            if (vncClient == null) return true;
            switch (item.getItemId()) {
                case 1: vncClient.tapKey(0xff1b); break;
                case 2: vncClient.tapKey(0xffbf); break;
                case 3: vncClient.tapKey(0xffc9); break;
                case 4: vncClient.tapKey(0xff0d); break;
                case 5: vncClient.tapKey(0xff09); break;
                case 6: vncClient.tapKey(0xffeb); break;
                case 7: vncClient.sendKeyCombo(new int[]{0xffe3, 0xffe9, 0xffff}); break;
                case 9: vncClient.sendKeyCombo(new int[]{0xffe1, 0xffc7}); break;
                case 10: vncClient.sendKeyCombo(new int[]{0xffe9, 0xff09}); break;
                case 11: vncClient.sendKeyCombo(new int[]{0xffe9, 0xffc1}); break;
                case 12: vncClient.sendKeyCombo(new int[]{0xffe3, 0xffe1, 0xff1b}); break;
            }
            return true;
        });
        popup.show();
    }

    private void showQemuLogDialog() {
        String logText = qemuRunner != null
                ? QemuProcessRunner.readLogTail(qemuRunner.getLogFile(), 6000)
                : "";
        if (logText.isEmpty()) {
            logText = "(empty)";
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
        surfaceView.setOnTouchListener((v, event) -> {
            if (vncClient == null || fbWidth <= 0 || fbHeight <= 0) {
                return false;
            }
            int action = event.getActionMasked();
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
        executor.execute(() -> {
            try {
                runOnUiThread(() -> {
                    tvBootStatus.setText(getString(R.string.vm_probing_runtime));
                    tvBootSubstatus.setText(vmConfig.name);
                });

                QemuRuntimeInstaller.installIfNeeded(this, msg ->
                        runOnUiThread(() -> tvBootSubstatus.setText(msg)));

                VirexonVirtualizationProbe.ProbeResult probe = VirexonVirtualizationProbe.probe();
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

                qemuRunner = new QemuProcessRunner(this, vmConfig, resolvedMode, vmManager.getVmDir(vmConfig.id));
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
                        runOnUiThread(() -> {
                            bootOverlay.setVisibility(View.GONE);
                            tvAccelStatus.setText(shortAccelBadge(resolvedMode) + " " + width + "x" + height);
                        });
                    }

                    @Override
                    public void onFramebufferUpdated(int[] pixels, int width, int height) {
                        renderFrame(pixels, width, height);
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
                vncClient.startAsync();
            } catch (Exception e) {
                runOnUiThread(() -> showVmExitError(-1, e.getMessage() != null ? e.getMessage() : e.toString()));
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
        if (!surfaceReady || width <= 0 || height <= 0) return;
        synchronized (renderLock) {
            if (framebufferBitmap == null || fbWidth != width || fbHeight != height) {
                if (framebufferBitmap != null && !framebufferBitmap.isRecycled()) {
                    framebufferBitmap.recycle();
                }
                framebufferBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                fbWidth = width;
                fbHeight = height;
                runOnUiThread(() -> {
                    bootOverlay.setVisibility(View.GONE);
                    if (resolvedMode != null) {
                        tvAccelStatus.setText(shortAccelBadge(resolvedMode) + " " + width + "x" + height);
                    }
                });
            }
            framebufferBitmap.setPixels(pixels, 0, width, 0, 0, width, height);
            drawBitmapToSurface();
            VirexonVmPresentation pres = externalPresentation;
            if (pres != null && pres.isSurfaceReady()) {
                pres.drawBitmap(framebufferBitmap, drawPaint);
            }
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
            return;
        }
        if (externalPresentation != null && externalPresentation.getDisplay() != null
                && externalPresentation.getDisplay().getDisplayId() == ext.getDisplayId()) {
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
        } catch (Exception ignored) {
            externalPresentation = null;
        }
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

    private void stopAndFinish() {
        if (!shuttingDown.compareAndSet(false, true)) {
            return;
        }
        if (VirexonSessionService.onStopRequested == stopRequestedCallback) {
            VirexonSessionService.onStopRequested = null;
        }
        VirexonSessionService.stop(this);
        if (!executor.isShutdown()) {
            executor.execute(() -> {
                if (vncClient != null) vncClient.close();
                if (qemuRunner != null) qemuRunner.stop();
            });
        }
        finish();
    }

    @Override
    protected void onDestroy() {
        if (shuttingDown.compareAndSet(false, true)) {
            if (VirexonSessionService.onStopRequested == stopRequestedCallback) {
                VirexonSessionService.onStopRequested = null;
            }
            VirexonSessionService.stop(this);
            if (vncClient != null) vncClient.close();
            if (qemuRunner != null) qemuRunner.stop();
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
        executor.shutdownNow();
        super.onDestroy();
    }
}
