// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import android.graphics.Bitmap;
import android.view.KeyEvent;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Minimal pure-Java RFB 3.8 (VNC) client supporting Raw, CopyRect, and DesktopSize encodings.
 */
public final class RfbVncClient {

    public static final int ENCODING_RAW = 0;
    public static final int ENCODING_COPYRECT = 1;
    public static final int ENCODING_DESKTOP_SIZE = -223;
    public static final int ENCODING_LAST_RECT = -224;

    private static final boolean NATIVE_BLIT_AVAILABLE;

    static {
        boolean loaded = false;
        try {
            System.loadLibrary("winlator");
            loaded = true;
        } catch (Throwable ignored) {
        }
        NATIVE_BLIT_AVAILABLE = loaded;
    }

    private static native boolean nativeDecodeRawBgrxRect(
            byte[] srcBytes,
            int rx,
            int ry,
            int rw,
            int rh,
            int[] dstPixels,
            int fbWidth,
            int fbHeight
    );

    private static native boolean nativeBlitArgbToBitmap(
            int[] srcPixels,
            int fbWidth,
            int fbHeight,
            int dirtyX,
            int dirtyY,
            int dirtyW,
            int dirtyH,
            Bitmap dstBitmap
    );

    public static boolean blitArgbToBitmap(
            int[] srcPixels,
            int fbWidth,
            int fbHeight,
            int dirtyX,
            int dirtyY,
            int dirtyW,
            int dirtyH,
            Bitmap dstBitmap
    ) {
        if (!NATIVE_BLIT_AVAILABLE || srcPixels == null || dstBitmap == null) {
            return false;
        }
        return nativeBlitArgbToBitmap(srcPixels, fbWidth, fbHeight, dirtyX, dirtyY, dirtyW, dirtyH, dstBitmap);
    }

    public interface FrameListener {
        void onConnected(int width, int height, String desktopName);
        void onFramebufferUpdated(int[] pixels, int width, int height);
        default void onFramebufferUpdated(int[] pixels, int width, int height, int dirtyX, int dirtyY, int dirtyW, int dirtyH) {
            onFramebufferUpdated(pixels, width, height);
        }
        void onDisconnected(String reason);
        default void onServerClipboard(String text) {}
    }

    private final String host;
    private final int port;
    private final FrameListener listener;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean trimRequested = new AtomicBoolean(false);
    private final Object writeLock = new Object();
    private final Object pointerLock = new Object();
    private boolean pointerMovePending = false;
    private int pendingPointerMask = 0;
    private int pendingPointerX = 0;
    private int pendingPointerY = 0;
    private int lastQueuedPointerMask = 0;
    private final ExecutorService sendExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "VirexonRfbSend");
        t.setDaemon(true);
        return t;
    });

    private static final int MAX_FRAME_BYTES = 64 * 1024 * 1024;
    private static final int MAX_CLIPBOARD_BYTES = 256 * 1024;

    private volatile Socket socket;
    private DataInputStream in;
    private DataOutputStream out;
    private volatile int width;
    private volatile int height;
    private int[] pixels = new int[0];
    private byte[] rawBuf = new byte[0];

    public RfbVncClient(String host, int port, FrameListener listener) {
        this.host = host;
        this.port = port;
        this.listener = listener;
    }

    public int getWidth() {
        return width;
    }

    public int getHeight() {
        return height;
    }

    public void startAsync() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        Thread thread = new Thread(this::runLoop, "VirexonRfbClient");
        thread.setDaemon(true);
        thread.start();
    }

    public void close() {
        running.set(false);
        sendExecutor.shutdownNow();
        Socket s = socket;
        socket = null;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    public void trimBuffers() {
        trimRequested.set(true);
    }

    private void runLoop() {
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);
        } catch (Throwable ignored) {
        }
        String disconnectReason = "Disconnected";
        try {
            connectWithRetry();
            handshake();

            if (listener != null) {
                listener.onConnected(width, height, "QEMU AArch64");
            }

            requestFramebufferUpdate(false, 0, 0, width, height);

            while (running.get()) {
                int msgType = in.readUnsignedByte();
                switch (msgType) {
                    case 0: // FramebufferUpdate
                        handleFramebufferUpdate();
                        if (trimRequested.compareAndSet(true, false) && rawBuf.length > 256 * 1024) {
                            rawBuf = new byte[0];
                        }
                        break;
                    case 1: // SetColourMapEntries
                        in.readUnsignedByte();
                        in.readUnsignedShort();
                        int nColors = in.readUnsignedShort();
                        in.skipBytes(nColors * 6);
                        break;
                    case 2: // Bell
                        break;
                    case 3: // ServerCutText
                        in.skipBytes(3);
                        int textLen = in.readInt();
                        if (textLen > 0) {
                            int readLen = Math.min(textLen, MAX_CLIPBOARD_BYTES);
                            byte[] clipBytes = new byte[readLen];
                            in.readFully(clipBytes);
                            if (textLen > readLen) {
                                int toSkip = textLen - readLen;
                                while (toSkip > 0) {
                                    int skipped = in.skipBytes(toSkip);
                                    if (skipped <= 0) break;
                                    toSkip -= skipped;
                                }
                            }
                            if (listener != null) {
                                listener.onServerClipboard(new String(clipBytes, StandardCharsets.ISO_8859_1));
                            }
                        }
                        break;
                    default:
                        throw new IOException("Unsupported RFB message type: " + msgType);
                }
            }
        } catch (EOFException eof) {
            disconnectReason = "VNC stream closed";
        } catch (Exception e) {
            disconnectReason = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        } finally {
            close();
            if (listener != null) {
                listener.onDisconnected(disconnectReason);
            }
        }
    }

    private void connectWithRetry() throws IOException, InterruptedException {
        IOException lastErr = null;
        for (int attempt = 0; attempt < 40 && running.get(); attempt++) {
            Socket s = new Socket();
            try {
                try {
                    s.setReceiveBufferSize(2 * 1024 * 1024);
                    s.setSendBufferSize(64 * 1024);
                } catch (Exception ignored) {
                }
                s.connect(new InetSocketAddress(host, port), 500);
                s.setTcpNoDelay(true);
                socket = s;
                in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 1024 * 1024));
                out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream(), 16384));
                return;
            } catch (IOException e) {
                lastErr = e;
                try {
                    s.close();
                } catch (IOException ignored) {
                }
                Thread.sleep(250);
            }
        }
        throw lastErr != null ? lastErr : new IOException("Unable to connect to VNC " + host + ":" + port);
    }

    private void handshake() throws IOException {
        byte[] serverVer = new byte[12];
        in.readFully(serverVer);
        String verStr = new String(serverVer, StandardCharsets.US_ASCII);
        if (!verStr.startsWith("RFB ")) {
            throw new IOException("Invalid RFB banner: " + verStr);
        }

        // Request RFB 3.8
        out.write("RFB 003.008\n".getBytes(StandardCharsets.US_ASCII));
        out.flush();

        int numSecTypes = in.readUnsignedByte();
        if (numSecTypes == 0) {
            int reasonLen = in.readInt();
            byte[] reasonBytes = new byte[Math.min(Math.max(0, reasonLen), 4096)];
            in.readFully(reasonBytes);
            throw new IOException("RFB security failed: " + new String(reasonBytes, StandardCharsets.UTF_8));
        }

        boolean hasNone = false;
        for (int i = 0; i < numSecTypes; i++) {
            int t = in.readUnsignedByte();
            if (t == 1) {
                hasNone = true;
            }
        }
        if (!hasNone) {
            throw new IOException("Server does not offer Security None");
        }
        out.writeByte(1);
        out.flush();

        int secResult = in.readInt();
        if (secResult != 0) {
            throw new IOException("RFB security rejected: code=" + secResult);
        }

        // ClientInit (shared = 1)
        out.writeByte(1);
        out.flush();

        width = Math.max(1, in.readUnsignedShort());
        height = Math.max(1, in.readUnsignedShort());
        pixels = new int[width * height];

        // Skip ServerInit PIXEL_FORMAT (16 bytes)
        in.skipBytes(16);
        int nameLen = in.readInt();
        if (nameLen > 0) {
            byte[] nameBytes = new byte[Math.min(nameLen, 4096)];
            in.readFully(nameBytes);
            if (nameLen > nameBytes.length) {
                in.skipBytes(nameLen - nameBytes.length);
            }
        }

        // SetPixelFormat: 32bpp little-endian true-color BGRX to ARGB_8888 when read as LE
        synchronized (writeLock) {
            out.writeByte(0); // msg type
            out.writeByte(0);
            out.writeByte(0);
            out.writeByte(0);
            out.writeByte(32); // bpp
            out.writeByte(24); // depth
            out.writeByte(0);  // big-endian = 0 (LE)
            out.writeByte(1);  // true-color = 1
            out.writeShort(255);
            out.writeShort(255);
            out.writeShort(255);
            out.writeByte(16); // red-shift
            out.writeByte(8);  // green-shift
            out.writeByte(0);  // blue-shift
            out.writeByte(0);
            out.writeByte(0);
            out.writeByte(0);

            // SetEncodings: Raw, CopyRect, DesktopSize, LastRect
            out.writeByte(2);
            out.writeByte(0);
            out.writeShort(4);
            out.writeInt(ENCODING_RAW);
            out.writeInt(ENCODING_COPYRECT);
            out.writeInt(ENCODING_DESKTOP_SIZE);
            out.writeInt(ENCODING_LAST_RECT);
            out.flush();
        }
    }

    private void handleFramebufferUpdate() throws IOException {
        in.readUnsignedByte(); // padding
        int numRects = in.readUnsignedShort();
        int dirtyMinX = Integer.MAX_VALUE;
        int dirtyMinY = Integer.MAX_VALUE;
        int dirtyMaxX = 0;
        int dirtyMaxY = 0;
        boolean hasDirty = false;

        for (int i = 0; i < numRects; i++) {
            int x = in.readUnsignedShort();
            int y = in.readUnsignedShort();
            int w = in.readUnsignedShort();
            int h = in.readUnsignedShort();
            int encoding = in.readInt();

            if (encoding == ENCODING_LAST_RECT) {
                break;
            } else if (encoding == ENCODING_DESKTOP_SIZE) {
                if (w > 0 && h > 0 && w <= 4096 && h <= 4096) {
                    width = w;
                    height = h;
                    pixels = new int[w * h];
                    dirtyMinX = 0;
                    dirtyMinY = 0;
                    dirtyMaxX = w;
                    dirtyMaxY = h;
                    hasDirty = true;
                }
            } else if (encoding == ENCODING_RAW) {
                if (w <= 0 || h <= 0) {
                    throw new IOException("Invalid RFB Raw rect dimensions: " + w + "x" + h);
                }
                long byteCountLong = (long) w * h * 4L;
                if (byteCountLong > MAX_FRAME_BYTES) {
                    throw new IOException("RFB Raw rect exceeds frame limit: " + byteCountLong);
                }
                int byteCount = (int) byteCountLong;
                if (rawBuf.length < byteCount) {
                    rawBuf = new byte[byteCount];
                }
                in.readFully(rawBuf, 0, byteCount);
                decodeRawBgrxRect(rawBuf, x, y, w, h, pixels, width, height);
                dirtyMinX = Math.min(dirtyMinX, x);
                dirtyMinY = Math.min(dirtyMinY, y);
                dirtyMaxX = Math.max(dirtyMaxX, x + w);
                dirtyMaxY = Math.max(dirtyMaxY, y + h);
                hasDirty = true;
            } else if (encoding == ENCODING_COPYRECT) {
                int srcX = in.readUnsignedShort();
                int srcY = in.readUnsignedShort();
                copyRect(srcX, srcY, x, y, w, h, pixels, width, height);
                dirtyMinX = Math.min(dirtyMinX, x);
                dirtyMinY = Math.min(dirtyMinY, y);
                dirtyMaxX = Math.max(dirtyMaxX, x + w);
                dirtyMaxY = Math.max(dirtyMaxY, y + h);
                hasDirty = true;
            } else {
                throw new IOException("Unsupported RFB encoding: " + encoding);
            }
        }

        // Request next incremental update before invoking listener so QEMU prepares the next frame in parallel.
        if (width > 0 && height > 0) {
            requestFramebufferUpdate(true, 0, 0, width, height);
        }

        if (listener != null && hasDirty && width > 0 && height > 0) {
            int cx = Math.max(0, Math.min(width - 1, dirtyMinX));
            int cy = Math.max(0, Math.min(height - 1, dirtyMinY));
            int cw = Math.max(0, Math.min(width, dirtyMaxX) - cx);
            int ch = Math.max(0, Math.min(height, dirtyMaxY) - cy);
            if (cw > 0 && ch > 0) {
                listener.onFramebufferUpdated(pixels, width, height, cx, cy, cw, ch);
            }
        }
    }

    public static void decodeRawBgrxRect(
            byte[] srcBytes,
            int rx,
            int ry,
            int rw,
            int rh,
            int[] dstPixels,
            int fbWidth,
            int fbHeight
    ) {
        if (srcBytes == null || dstPixels == null || rw <= 0 || rh <= 0 || fbWidth <= 0 || fbHeight <= 0) return;
        long requiredBytes = (long) rw * rh * 4L;
        if (requiredBytes > Integer.MAX_VALUE || srcBytes.length < requiredBytes) return;
        if (dstPixels.length < (long) fbWidth * fbHeight) return;
        if (NATIVE_BLIT_AVAILABLE && nativeDecodeRawBgrxRect(srcBytes, rx, ry, rw, rh, dstPixels, fbWidth, fbHeight)) {
            return;
        }

        int rowStart = Math.max(0, -ry);
        int rowEnd = Math.min(rh, fbHeight - ry);
        int colStart = Math.max(0, -rx);
        int colEnd = Math.min(rw, fbWidth - rx);
        if (rowStart >= rowEnd || colStart >= colEnd) return;

        IntBuffer intBuf = ByteBuffer.wrap(srcBytes, 0, (int) requiredBytes)
                .order(ByteOrder.LITTLE_ENDIAN)
                .asIntBuffer();

        if (rx == 0 && rw == fbWidth && rowStart == 0 && rowEnd == rh && colStart == 0 && colEnd == rw) {
            int dstStart = ry * fbWidth;
            int count = rw * rh;
            final int strip = 4096;
            for (int off = 0; off < count; off += strip) {
                int n = Math.min(strip, count - off);
                int dstOff = dstStart + off;
                intBuf.get(dstPixels, dstOff, n);
                for (int i = dstOff, end = dstOff + n; i < end; i++) {
                    dstPixels[i] |= 0xff000000;
                }
            }
            return;
        }

        int copyCols = colEnd - colStart;
        for (int row = rowStart; row < rowEnd; row++) {
            intBuf.position(row * rw + colStart);
            int dstStart = (ry + row) * fbWidth + rx + colStart;
            intBuf.get(dstPixels, dstStart, copyCols);
            for (int i = dstStart, end = dstStart + copyCols; i < end; i++) {
                dstPixels[i] |= 0xff000000;
            }
        }
    }

    public static void copyRect(
            int srcX,
            int srcY,
            int dstX,
            int dstY,
            int w,
            int h,
            int[] pixels,
            int fbWidth,
            int fbHeight
    ) {
        if (w <= 0 || h <= 0 || pixels == null || fbWidth <= 0 || fbHeight <= 0) return;
        if (pixels.length < (long) fbWidth * fbHeight) return;
        int rowStart = Math.max(0, Math.max(-srcY, -dstY));
        int rowEnd = Math.min(h, Math.min(fbHeight - srcY, fbHeight - dstY));
        int colStart = Math.max(0, Math.max(-srcX, -dstX));
        int colEnd = Math.min(w, Math.min(fbWidth - srcX, fbWidth - dstX));
        if (rowStart >= rowEnd || colStart >= colEnd) return;

        int copyCols = colEnd - colStart;
        if (dstY > srcY) {
            for (int row = rowEnd - 1; row >= rowStart; row--) {
                int srcPos = (srcY + row) * fbWidth + srcX + colStart;
                int dstPos = (dstY + row) * fbWidth + dstX + colStart;
                System.arraycopy(pixels, srcPos, pixels, dstPos, copyCols);
            }
        } else {
            for (int row = rowStart; row < rowEnd; row++) {
                int srcPos = (srcY + row) * fbWidth + srcX + colStart;
                int dstPos = (dstY + row) * fbWidth + dstX + colStart;
                System.arraycopy(pixels, srcPos, pixels, dstPos, copyCols);
            }
        }
    }

    private void requestFramebufferUpdate(boolean incremental, int x, int y, int w, int h) throws IOException {
        synchronized (writeLock) {
            if (out == null) return;
            out.writeByte(3);
            out.writeByte(incremental ? 1 : 0);
            out.writeShort(x);
            out.writeShort(y);
            out.writeShort(w);
            out.writeShort(h);
            out.flush();
        }
    }

    public void sendPointerEvent(int buttonMask, int x, int y) {
        if (!running.get() || sendExecutor.isShutdown()) return;
        final int mask = buttonMask & 0xff;
        final int clampedX = Math.max(0, Math.min(Math.max(0, width - 1), x));
        final int clampedY = Math.max(0, Math.min(Math.max(0, height - 1), y));
        final boolean shouldScheduleMove;
        synchronized (pointerLock) {
            if (mask == lastQueuedPointerMask) {
                pendingPointerMask = mask;
                pendingPointerX = clampedX;
                pendingPointerY = clampedY;
                if (pointerMovePending) {
                    return;
                }
                pointerMovePending = true;
                shouldScheduleMove = true;
            } else {
                pointerMovePending = false;
                lastQueuedPointerMask = mask;
                shouldScheduleMove = false;
            }
        }
        try {
            sendExecutor.execute(() -> {
                final int sendMask;
                final int sendX;
                final int sendY;
                if (shouldScheduleMove) {
                    synchronized (pointerLock) {
                        if (!pointerMovePending) {
                            return;
                        }
                        pointerMovePending = false;
                        sendMask = pendingPointerMask;
                        sendX = pendingPointerX;
                        sendY = pendingPointerY;
                    }
                } else {
                    sendMask = mask;
                    sendX = clampedX;
                    sendY = clampedY;
                }
                synchronized (writeLock) {
                    if (out == null) return;
                    try {
                        out.writeByte(5);
                        out.writeByte(sendMask);
                        out.writeShort(sendX);
                        out.writeShort(sendY);
                        out.flush();
                    } catch (IOException ignored) {
                    }
                }
            });
        } catch (RejectedExecutionException ignored) {
            if (shouldScheduleMove) {
                synchronized (pointerLock) {
                    pointerMovePending = false;
                }
            }
        }
    }

    public static byte[] encodeClientCutText(String text) {
        byte[] payload = (text == null ? "" : text).getBytes(StandardCharsets.ISO_8859_1);
        int len = Math.min(payload.length, MAX_CLIPBOARD_BYTES);
        byte[] msg = new byte[8 + len];
        msg[0] = 6; // RFB ClientCutText
        msg[4] = (byte) ((len >>> 24) & 0xff);
        msg[5] = (byte) ((len >>> 16) & 0xff);
        msg[6] = (byte) ((len >>> 8) & 0xff);
        msg[7] = (byte) (len & 0xff);
        System.arraycopy(payload, 0, msg, 8, len);
        return msg;
    }

    public void sendClientCutText(String text) {
        if (!running.get() || text == null || text.isEmpty() || sendExecutor.isShutdown()) return;
        final byte[] msg = encodeClientCutText(text);
        try {
            sendExecutor.execute(() -> {
                synchronized (writeLock) {
                    if (out == null) return;
                    try {
                        out.write(msg);
                        out.flush();
                    } catch (IOException ignored) {
                    }
                }
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    public void sendRightClick(int x, int y) {
        sendPointerEvent(4, x, y);
        sendPointerEvent(0, x, y);
    }

    public void sendScrollEvent(int x, int y, boolean scrollUp) {
        sendPointerEvent(scrollUp ? 8 : 16, x, y);
        sendPointerEvent(0, x, y);
    }

    public void sendKeyEvent(boolean down, int keysym) {
        if (!running.get() || keysym <= 0 || sendExecutor.isShutdown()) return;
        try {
            sendExecutor.execute(() -> {
                synchronized (writeLock) {
                    if (out == null) return;
                    try {
                        out.writeByte(4);
                        out.writeByte(down ? 1 : 0);
                        out.writeShort(0);
                        out.writeInt(keysym);
                        out.flush();
                    } catch (IOException ignored) {
                    }
                }
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    public void tapKey(int keysym) {
        sendKeyEvent(true, keysym);
        sendKeyEvent(false, keysym);
    }

    public void sendKeyCombo(int[] keysyms) {
        if (!running.get() || keysyms == null || keysyms.length == 0 || sendExecutor.isShutdown()) return;
        try {
            sendExecutor.execute(() -> {
                synchronized (writeLock) {
                    if (out == null) return;
                    try {
                        for (int ks : keysyms) {
                            out.writeByte(4);
                            out.writeByte(1);
                            out.writeShort(0);
                            out.writeInt(ks);
                        }
                        for (int i = keysyms.length - 1; i >= 0; i--) {
                            out.writeByte(4);
                            out.writeByte(0);
                            out.writeShort(0);
                            out.writeInt(keysyms[i]);
                        }
                        out.flush();
                    } catch (IOException ignored) {
                    }
                }
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    public static int androidKeyToKeysym(KeyEvent event) {
        if (event == null) return 0;
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                return 0xff0d;
            case KeyEvent.KEYCODE_DEL:
                return 0xff08;
            case KeyEvent.KEYCODE_FORWARD_DEL:
                return 0xffff;
            case KeyEvent.KEYCODE_TAB:
                return 0xff09;
            case KeyEvent.KEYCODE_ESCAPE:
                return 0xff1b;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                return 0xff51;
            case KeyEvent.KEYCODE_DPAD_UP:
                return 0xff52;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return 0xff53;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return 0xff54;
            case KeyEvent.KEYCODE_HOME:
                return 0xff50;
            case KeyEvent.KEYCODE_MOVE_END:
                return 0xff57;
            case KeyEvent.KEYCODE_PAGE_UP:
                return 0xff55;
            case KeyEvent.KEYCODE_PAGE_DOWN:
                return 0xff56;
            case KeyEvent.KEYCODE_F1:
                return 0xffbe;
            case KeyEvent.KEYCODE_F2:
                return 0xffbf;
            case KeyEvent.KEYCODE_F3:
                return 0xffc0;
            case KeyEvent.KEYCODE_F4:
                return 0xffc1;
            case KeyEvent.KEYCODE_F5:
                return 0xffc2;
            case KeyEvent.KEYCODE_F6:
                return 0xffc3;
            case KeyEvent.KEYCODE_F7:
                return 0xffc4;
            case KeyEvent.KEYCODE_F8:
                return 0xffc5;
            case KeyEvent.KEYCODE_F9:
                return 0xffc6;
            case KeyEvent.KEYCODE_F10:
                return 0xffc7;
            case KeyEvent.KEYCODE_F11:
                return 0xffc8;
            case KeyEvent.KEYCODE_F12:
                return 0xffc9;
            case KeyEvent.KEYCODE_INSERT:
                return 0xff63;
            case KeyEvent.KEYCODE_SYSRQ:
                return 0xff61;
            case KeyEvent.KEYCODE_CAPS_LOCK:
                return 0xffe5;
            case KeyEvent.KEYCODE_SHIFT_LEFT:
                return 0xffe1;
            case KeyEvent.KEYCODE_SHIFT_RIGHT:
                return 0xffe2;
            case KeyEvent.KEYCODE_CTRL_LEFT:
                return 0xffe3;
            case KeyEvent.KEYCODE_CTRL_RIGHT:
                return 0xffe4;
            case KeyEvent.KEYCODE_ALT_LEFT:
                return 0xffe9;
            case KeyEvent.KEYCODE_ALT_RIGHT:
                return 0xffea;
            case KeyEvent.KEYCODE_META_LEFT:
                return 0xffeb;
            case KeyEvent.KEYCODE_META_RIGHT:
                return 0xffec;
            default:
                int uni = event.getUnicodeChar();
                if (uni >= 0x20 && uni <= 0x7e) {
                    return uni;
                }
                if (uni >= 0x80) {
                    return 0x01000000 | uni;
                }
                return 0;
        }
    }
}
