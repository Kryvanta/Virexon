// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.Surface;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Hardware H.264 (AVC Baseline) Surface encoder feeding VM framebuffer updates to Laptop Mode 2.0.
 */
public final class VmH264Encoder {

    public interface PacketListener {
        void onPacket(byte[] data, long ptsUs, boolean isKeyFrame, boolean isConfig);
    }

    private static final String TAG = "VirexonH264";
    private static final int BIT_RATE = 6_000_000;
    private static final int FRAME_RATE = 60;
    private static final int MAX_LONG_EDGE = 1920;
    private static final int MAX_SHORT_EDGE = 1080;

    private final int srcWidth;
    private final int srcHeight;
    private final int encWidth;
    private final int encHeight;
    private final PacketListener listener;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final Rect srcRect = new Rect();
    private final RectF dstRect = new RectF();

    private MediaCodec codec;
    private Surface inputSurface;
    private Thread outputThread;
    private boolean useHardwareCanvas = true;

    public VmH264Encoder(int srcWidth, int srcHeight, PacketListener listener) throws IOException {
        this.srcWidth = Math.max(16, srcWidth);
        this.srcHeight = Math.max(16, srcHeight);
        int[] dims = computeEncoderDimensions(this.srcWidth, this.srcHeight);
        this.encWidth = dims[0];
        this.encHeight = dims[1];
        this.listener = listener;
        prepareAndStart();
    }

    public int getSrcWidth() {
        return srcWidth;
    }

    public int getSrcHeight() {
        return srcHeight;
    }

    public int getEncWidth() {
        return encWidth;
    }

    public int getEncHeight() {
        return encHeight;
    }

    private void prepareAndStart() throws IOException {
        MediaCodec mc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        try {
            try {
                mc.configure(createFormat(true), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            } catch (Exception e) {
                Log.w(TAG, "Full H.264 profile config rejected, falling back to minimal config", e);
                mc.reset();
                mc.configure(createFormat(false), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            }
            inputSurface = mc.createInputSurface();
            mc.start();
            codec = mc;
            running.set(true);
            outputThread = new Thread(this::drainOutputLoop, "VirexonH264Out");
            outputThread.setDaemon(true);
            outputThread.start();
        } catch (Throwable t) {
            running.set(false);
            try {
                mc.release();
            } catch (Exception ignored) {
            }
            if (inputSurface != null) {
                try {
                    inputSurface.release();
                } catch (Exception ignored) {
                }
                inputSurface = null;
            }
            if (t instanceof IOException) {
                throw (IOException) t;
            }
            throw new IOException("Failed to initialize H.264 encoder: " + t.getMessage(), t);
        }
    }

    private MediaFormat createFormat(boolean withProfile) {
        MediaFormat fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, encWidth, encHeight);
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE);
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, FRAME_RATE);
        fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
        fmt.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L);
        if (withProfile) {
            fmt.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline);
            fmt.setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel41);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
            }
        }
        return fmt;
    }

    public boolean submitBitmap(Bitmap bitmap, Paint paint) {
        Surface surf = inputSurface;
        if (!running.get() || surf == null || !surf.isValid() || bitmap == null || bitmap.isRecycled()) {
            return false;
        }
        Canvas canvas = null;
        try {
            if (useHardwareCanvas) {
                try {
                    canvas = surf.lockHardwareCanvas();
                } catch (UnsupportedOperationException | IllegalStateException | IllegalArgumentException e) {
                    useHardwareCanvas = false;
                    canvas = null;
                }
                if (canvas == null) {
                    useHardwareCanvas = false;
                }
            }
            if (canvas == null) {
                canvas = surf.lockCanvas(null);
            }
            if (canvas == null) {
                return false;
            }
            srcRect.set(0, 0, bitmap.getWidth(), bitmap.getHeight());
            dstRect.set(0f, 0f, encWidth, encHeight);
            canvas.drawBitmap(bitmap, srcRect, dstRect, paint);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "submitBitmap failed", e);
            return false;
        } finally {
            if (canvas != null) {
                try {
                    surf.unlockCanvasAndPost(canvas);
                } catch (Exception ignored) {
                }
            }
        }
    }

    public void requestKeyFrame() {
        MediaCodec mc = codec;
        if (!running.get() || mc == null) return;
        try {
            Bundle b = new Bundle();
            b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            mc.setParameters(b);
        } catch (Exception ignored) {
        }
    }

    public void stop() {
        running.set(false);
        Thread t = outputThread;
        outputThread = null;
        if (t != null) {
            t.interrupt();
            try {
                t.join(800L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        MediaCodec mc = codec;
        codec = null;
        if (mc != null) {
            try {
                mc.stop();
            } catch (Exception ignored) {
            }
            try {
                mc.release();
            } catch (Exception ignored) {
            }
        }
        Surface surf = inputSurface;
        inputSurface = null;
        if (surf != null) {
            try {
                surf.release();
            } catch (Exception ignored) {
            }
        }
    }

    private void drainOutputLoop() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (running.get()) {
            MediaCodec mc = codec;
            if (mc == null) break;
            try {
                int index = mc.dequeueOutputBuffer(info, 100_000L);
                if (index < 0) continue;
                ByteBuffer buf = mc.getOutputBuffer(index);
                if (buf != null && info.size > 0 && listener != null) {
                    byte[] data = new byte[info.size];
                    buf.position(info.offset);
                    buf.get(data);
                    boolean isKey = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                    boolean isConfig = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                    listener.onPacket(data, info.presentationTimeUs, isKey, isConfig);
                }
                mc.releaseOutputBuffer(index, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    break;
                }
            } catch (IllegalStateException e) {
                break;
            } catch (Exception e) {
                if (running.get()) {
                    Log.w(TAG, "Encoder drain error", e);
                }
                break;
            }
        }
    }

    static int[] computeEncoderDimensions(int width, int height) {
        int longEdge = Math.max(width, height);
        int shortEdge = Math.min(width, height);
        float scale = Math.min(
                longEdge > MAX_LONG_EDGE ? (float) MAX_LONG_EDGE / longEdge : 1f,
                shortEdge > MAX_SHORT_EDGE ? (float) MAX_SHORT_EDGE / shortEdge : 1f
        );
        int w = Math.max(16, Math.round(width * scale)) & ~1;
        int h = Math.max(16, Math.round(height * scale)) & ~1;
        return new int[]{w, h};
    }
}
