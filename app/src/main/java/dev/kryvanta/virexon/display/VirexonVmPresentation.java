// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.display;

import android.app.Presentation;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Bundle;
import android.view.Display;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.WindowManager;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Fullscreen external display Presentation rendering VM frames with sRGB colorMode
 * and hardware-accelerated SurfaceCanvas scaling so HDMI / USB-C DP monitors stay responsive.
 */
public final class VirexonVmPresentation extends Presentation implements SurfaceHolder.Callback {

    private SurfaceView surfaceView;
    private volatile boolean surfaceReady = false;
    private final AtomicBoolean useHardwareCanvas = new AtomicBoolean(true);
    private final Rect srcRect = new Rect();
    private final RectF dstRect = new RectF();
    private final Runnable onReadyOrResized;

    public VirexonVmPresentation(Context outerContext, Display display, Runnable onReadyOrResized) {
        super(outerContext, display, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen);
        this.onReadyOrResized = onReadyOrResized;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getWindow() != null) {
            getWindow().setColorMode(ActivityInfo.COLOR_MODE_DEFAULT);
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_FULLSCREEN);
            ExternalDisplayHelper.applyOptimalDisplayMode(getWindow(), getDisplay());
        }
        FrameLayout root = new FrameLayout(getContext());
        root.setBackgroundColor(Color.BLACK);
        surfaceView = new SurfaceView(getContext());
        surfaceView.getHolder().setFormat(PixelFormat.OPAQUE);
        surfaceView.getHolder().addCallback(this);
        root.addView(surfaceView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
        ));
        setContentView(root);
    }

    public boolean isSurfaceReady() {
        return surfaceReady && surfaceView != null;
    }

    public void drawBitmap(Bitmap bitmap, Paint paint) {
        if (!surfaceReady || surfaceView == null || bitmap == null || bitmap.isRecycled()) {
            return;
        }
        VmSurfaceRenderer.drawFit(surfaceView.getHolder(), bitmap, paint, srcRect, dstRect, useHardwareCanvas);
    }

    @Override
    public void surfaceCreated(@NonNull SurfaceHolder holder) {
        surfaceReady = true;
        if (onReadyOrResized != null) onReadyOrResized.run();
    }

    @Override
    public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {
        if (onReadyOrResized != null) onReadyOrResized.run();
    }

    @Override
    public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
        surfaceReady = false;
    }
}
