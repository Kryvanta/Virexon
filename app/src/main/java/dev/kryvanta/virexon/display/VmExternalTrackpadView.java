// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.display;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.Nullable;

/**
 * Zero-allocation Monolith trackpad surface used on the phone screen while a Windows VM
 * is presented fullscreen on an external display.
 */
public final class VmExternalTrackpadView extends View {

    public interface TrackpadListener {
        void onRelativeMove(float dx, float dy);
        void onLeftClick();
        void onRightClick();
        void onScroll(boolean scrollUp);
        void onDragStateChanged(boolean dragging);
        boolean onHardwareMouse(MotionEvent event);
    }

    private static final int MAX_POINTS = 10;
    private static final float SENSITIVITY = 1.4f;
    private static final float TAP_SLOP_PX = 18f;
    private static final long TAP_TIMEOUT_MS = 280L;
    private static final long DOUBLE_TAP_TIMEOUT_MS = 300L;
    private static final float DOUBLE_TAP_SLOP_PX = 42f;
    private static final float SCROLL_STEP_PX = 24f;

    private final float density;
    private final float ringRadiusPx;
    private final float[] touchPoints = new float[MAX_POINTS * 2];
    private int touchPointCount = 0;

    private final Paint gridPaint;
    private final Bitmap tileBitmap;
    private final Paint touchFillPaint;
    private final Paint touchStrokePaint;

    private TrackpadListener listener;
    private float lastX = 0f;
    private float lastY = 0f;
    private float downX = 0f;
    private float downY = 0f;
    private long downTimeMs = 0L;
    private int maxPointers = 0;
    private boolean movedBeyondSlop = false;
    private float scrollAccumY = 0f;
    private long lastTapUpTimeMs = -1L;
    private float lastTapX = 0f;
    private float lastTapY = 0f;
    private boolean dragHoldActive = false;

    public VmExternalTrackpadView(Context context) {
        this(context, null);
    }

    public VmExternalTrackpadView(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public VmExternalTrackpadView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        density = getResources().getDisplayMetrics().density;
        ringRadiusPx = 28f * density;

        int stepPx = Math.max(8, Math.round(28f * density));
        float dotRadiusPx = 1.2f * density;
        tileBitmap = Bitmap.createBitmap(stepPx, stepPx, Bitmap.Config.ARGB_8888);
        Canvas tileCanvas = new Canvas(tileBitmap);
        Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        dotPaint.setColor(0x16FFFFFF);
        dotPaint.setStyle(Paint.Style.FILL);
        tileCanvas.drawCircle(stepPx * 0.5f, stepPx * 0.5f, dotRadiusPx, dotPaint);

        gridPaint = new Paint();
        gridPaint.setShader(new BitmapShader(tileBitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));

        touchFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        touchFillPaint.setColor(0x2E0A84FF);
        touchFillPaint.setStyle(Paint.Style.FILL);

        touchStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        touchStrokePaint.setColor(0x880A84FF);
        touchStrokePaint.setStyle(Paint.Style.STROKE);
        touchStrokePaint.setStrokeWidth(1.5f * density);
    }

    public void setTrackpadListener(@Nullable TrackpadListener listener) {
        this.listener = listener;
    }

    public void resetGestureState() {
        if (dragHoldActive && listener != null) {
            listener.onDragStateChanged(false);
        }
        dragHoldActive = false;
        maxPointers = 0;
        movedBeyondSlop = false;
        scrollAccumY = 0f;
        lastTapUpTimeMs = -1L;
        if (touchPointCount != 0) {
            touchPointCount = 0;
            invalidate();
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getPointerCount() <= 0) {
            return false;
        }
        if (event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE) {
            return listener != null && listener.onHardwareMouse(event);
        }

        updateTouchVisuals(event);

        int action = event.getActionMasked();
        int count = event.getPointerCount();
        float x = event.getX(0);
        float y = event.getY(0);

        switch (action) {
            case MotionEvent.ACTION_DOWN:
                onGestureDown(1, x, y, event.getEventTime());
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                if (count > maxPointers) maxPointers = count;
                lastX = x;
                lastY = y;
                return true;
            case MotionEvent.ACTION_MOVE:
                onGestureMove(count, x, y);
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                return true;
            case MotionEvent.ACTION_UP:
                onGestureUp(event.getEventTime(), false);
                return true;
            case MotionEvent.ACTION_CANCEL:
                onGestureUp(event.getEventTime(), true);
                return true;
            default:
                return false;
        }
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent event) {
        if (listener != null && event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            if (listener.onHardwareMouse(event)) {
                return true;
            }
        }
        return super.onGenericMotionEvent(event);
    }

    private void updateTouchVisuals(MotionEvent event) {
        int masked = event.getActionMasked();
        if (masked == MotionEvent.ACTION_UP || masked == MotionEvent.ACTION_CANCEL) {
            if (touchPointCount != 0) {
                touchPointCount = 0;
                invalidate();
            }
            return;
        }
        int upIdx = (masked == MotionEvent.ACTION_POINTER_UP) ? event.getActionIndex() : -1;
        int out = 0;
        int count = event.getPointerCount();
        for (int i = 0; i < count && out < MAX_POINTS; i++) {
            if (i == upIdx) continue;
            touchPoints[out * 2] = event.getX(i);
            touchPoints[out * 2 + 1] = event.getY(i);
            out++;
        }
        touchPointCount = out;
        invalidate();
    }

    private void onGestureDown(int pointerCount, float x, float y, long timeMs) {
        downX = x;
        downY = y;
        lastX = x;
        lastY = y;
        downTimeMs = timeMs;
        maxPointers = pointerCount;
        movedBeyondSlop = false;
        scrollAccumY = 0f;

        if (pointerCount == 1
                && lastTapUpTimeMs >= 0L
                && (timeMs - lastTapUpTimeMs) >= 0L
                && (timeMs - lastTapUpTimeMs) <= DOUBLE_TAP_TIMEOUT_MS
                && Math.hypot(x - lastTapX, y - lastTapY) <= DOUBLE_TAP_SLOP_PX) {
            dragHoldActive = true;
            lastTapUpTimeMs = -1L;
            if (listener != null) {
                listener.onDragStateChanged(true);
            }
        } else {
            dragHoldActive = false;
        }
    }

    private void onGestureMove(int pointerCount, float x, float y) {
        if (pointerCount > maxPointers) maxPointers = pointerCount;
        float dx = x - lastX;
        float dy = y - lastY;
        lastX = x;
        lastY = y;

        if (Math.hypot(x - downX, y - downY) > TAP_SLOP_PX) {
            movedBeyondSlop = true;
        }

        if (pointerCount >= 2) {
            scrollAccumY += dy;
            float stepPx = SCROLL_STEP_PX * Math.max(1f, density * 0.5f);
            if (Math.abs(scrollAccumY) >= stepPx) {
                int ticks = (int) (scrollAccumY / stepPx);
                scrollAccumY -= ticks * stepPx;
                if (ticks != 0 && listener != null) {
                    boolean scrollUp = ticks > 0;
                    int steps = Math.min(4, Math.abs(ticks));
                    for (int i = 0; i < steps; i++) {
                        listener.onScroll(scrollUp);
                    }
                }
            }
        } else if (pointerCount == 1 && maxPointers == 1) {
            if ((dx != 0f || dy != 0f) && listener != null) {
                listener.onRelativeMove(dx * SENSITIVITY, dy * SENSITIVITY);
            }
        }
    }

    private void onGestureUp(long timeMs, boolean cancelled) {
        if (dragHoldActive) {
            dragHoldActive = false;
            lastTapUpTimeMs = -1L;
            if (listener != null) {
                listener.onDragStateChanged(false);
            }
        } else if (!cancelled && !movedBeyondSlop && (timeMs - downTimeMs) <= TAP_TIMEOUT_MS) {
            if (maxPointers >= 2) {
                lastTapUpTimeMs = -1L;
                if (listener != null) {
                    listener.onRightClick();
                }
            } else {
                lastTapUpTimeMs = timeMs;
                lastTapX = downX;
                lastTapY = downY;
                if (listener != null) {
                    listener.onLeftClick();
                }
            }
        } else {
            lastTapUpTimeMs = -1L;
        }
        maxPointers = 0;
        movedBeyondSlop = false;
        scrollAccumY = 0f;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawRect(0f, 0f, getWidth(), getHeight(), gridPaint);
        for (int i = 0; i < touchPointCount; i++) {
            float tx = touchPoints[i * 2];
            float ty = touchPoints[i * 2 + 1];
            canvas.drawCircle(tx, ty, ringRadiusPx, touchFillPaint);
            canvas.drawCircle(tx, ty, ringRadiusPx, touchStrokePaint);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        gridPaint.setShader(null);
        if (!tileBitmap.isRecycled()) {
            tileBitmap.recycle();
        }
    }
}
