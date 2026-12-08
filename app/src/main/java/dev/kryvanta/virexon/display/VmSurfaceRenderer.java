// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.display;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.SurfaceHolder;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Aspect-preserving framebuffer renderer shared between primary and external VM displays.
 * Uses GPU-accelerated hardware canvas when supported and falls back to software canvas otherwise.
 */
public final class VmSurfaceRenderer {

    private VmSurfaceRenderer() {
    }

    public static boolean drawFit(
            SurfaceHolder holder,
            Bitmap bitmap,
            Paint paint,
            Rect srcRect,
            RectF dstRect
    ) {
        return drawFit(holder, bitmap, paint, srcRect, dstRect, null);
    }

    public static boolean drawFit(
            SurfaceHolder holder,
            Bitmap bitmap,
            Paint paint,
            Rect srcRect,
            RectF dstRect,
            AtomicBoolean useHardwareCanvas
    ) {
        if (holder == null || bitmap == null || bitmap.isRecycled()) {
            return false;
        }
        Canvas canvas = null;
        try {
            if (useHardwareCanvas == null || useHardwareCanvas.get()) {
                try {
                    canvas = holder.lockHardwareCanvas();
                } catch (UnsupportedOperationException | IllegalStateException | IllegalArgumentException e) {
                    if (useHardwareCanvas != null) {
                        useHardwareCanvas.set(false);
                    }
                    canvas = null;
                }
                if (canvas == null && useHardwareCanvas != null) {
                    useHardwareCanvas.set(false);
                }
            }
            if (canvas == null) {
                canvas = holder.lockCanvas();
            }
            if (canvas == null) {
                return false;
            }
            int vw = canvas.getWidth();
            int vh = canvas.getHeight();
            int bw = bitmap.getWidth();
            int bh = bitmap.getHeight();
            if (bw <= 0 || bh <= 0 || vw <= 0 || vh <= 0) {
                return false;
            }
            float scale = Math.min((float) vw / bw, (float) vh / bh);
            float dw = bw * scale;
            float dh = bh * scale;
            float left = (vw - dw) * 0.5f;
            float top = (vh - dh) * 0.5f;
            if (left > 0.5f || top > 0.5f) {
                canvas.drawColor(Color.BLACK);
            }
            srcRect.set(0, 0, bw, bh);
            dstRect.set(left, top, left + dw, top + dh);
            canvas.drawBitmap(bitmap, srcRect, dstRect, paint);
            return true;
        } catch (Exception ignored) {
            return false;
        } finally {
            if (canvas != null) {
                try {
                    holder.unlockCanvasAndPost(canvas);
                } catch (Exception ignored) {
                }
            }
        }
    }
}
