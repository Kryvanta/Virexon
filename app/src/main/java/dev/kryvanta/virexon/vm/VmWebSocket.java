// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import android.util.Base64;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Minimal RFC 6455 WebSocket helper matching Kryvanta Stream 2.0 binary framing.
 */
final class VmWebSocket {

    private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    static final int OP_TEXT = 0x1;
    static final int OP_BINARY = 0x2;
    static final int OP_CLOSE = 0x8;
    static final int OP_PING = 0x9;
    static final int OP_PONG = 0xA;
    static final int FLAG_KEY = 2;
    static final int FLAG_AUDIO = 0x80;

    static final class Frame {
        final int opcode;
        final byte[] payload;

        Frame(int opcode, byte[] payload) {
            this.opcode = opcode;
            this.payload = payload;
        }

        String text() {
            return new String(payload, StandardCharsets.UTF_8);
        }
    }

    private VmWebSocket() {}

    static String acceptKey(String clientKey) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] digest = md.digest((clientKey.trim() + GUID).getBytes(StandardCharsets.US_ASCII));
            return Base64.encodeToString(digest, Base64.NO_WRAP);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 unavailable", e);
        }
    }

    static String handshakeResponse(String clientKey) {
        return "HTTP/1.1 101 Switching Protocols\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + acceptKey(clientKey) + "\r\n\r\n";
    }

    static byte[] frame(int opcode, byte[] payload) {
        int len = payload != null ? payload.length : 0;
        byte[] out = allocFrame(opcode, len);
        int hdrLen = out.length - len;
        if (len > 0) {
            System.arraycopy(payload, 0, out, hdrLen, len);
        }
        return out;
    }

    static byte[] frameVideoPacket(boolean isKey, long ptsUs, byte[] config, byte[] data) {
        int cfgLen = (isKey && config != null) ? config.length : 0;
        int dataLen = data != null ? data.length : 0;
        int payloadLen = 9 + cfgLen + dataLen;
        byte[] out = allocFrame(OP_BINARY, payloadLen);
        int pos = out.length - payloadLen;
        out[pos++] = (byte) (isKey ? FLAG_KEY : 0);
        for (int i = 0; i < 8; i++) {
            out[pos++] = (byte) ((ptsUs >>> (56 - 8 * i)) & 0xff);
        }
        if (cfgLen > 0) {
            System.arraycopy(config, 0, out, pos, cfgLen);
            pos += cfgLen;
        }
        if (dataLen > 0) {
            System.arraycopy(data, 0, out, pos, dataLen);
        }
        return out;
    }

    static byte[] frameAudioPacket(int sampleRate, int channels, byte[] pcm, int length) {
        int len = Math.max(0, Math.min(length, pcm != null ? pcm.length : 0));
        int payloadLen = 4 + len;
        byte[] out = allocFrame(OP_BINARY, payloadLen);
        int pos = out.length - payloadLen;
        out[pos++] = (byte) FLAG_AUDIO;
        out[pos++] = (byte) ((sampleRate >> 8) & 0xff);
        out[pos++] = (byte) (sampleRate & 0xff);
        out[pos++] = (byte) (channels & 0xff);
        if (len > 0) {
            System.arraycopy(pcm, 0, out, pos, len);
        }
        return out;
    }

    private static byte[] allocFrame(int opcode, int len) {
        int headerSize;
        if (len < 126) {
            headerSize = 2;
        } else if (len <= 0xFFFF) {
            headerSize = 4;
        } else {
            headerSize = 10;
        }
        byte[] out = new byte[headerSize + len];
        out[0] = (byte) (0x80 | opcode);
        if (headerSize == 2) {
            out[1] = (byte) len;
        } else if (headerSize == 4) {
            out[1] = 126;
            out[2] = (byte) ((len >> 8) & 0xff);
            out[3] = (byte) (len & 0xff);
        } else {
            out[1] = 127;
            long l = len;
            for (int i = 0; i < 8; i++) {
                out[2 + i] = (byte) ((l >>> (56 - 8 * i)) & 0xff);
            }
        }
        return out;
    }

    static Frame readFrame(InputStream in, int maxSize) throws IOException {
        int b0 = readByteOrThrow(in);
        int b1 = readByteOrThrow(in);
        int opcode = b0 & 0x0F;
        boolean masked = (b1 & 0x80) != 0;
        long len = b1 & 0x7F;
        if (len == 126L) {
            len = ((long) readByteOrThrow(in) << 8) | readByteOrThrow(in);
        } else if (len == 127L) {
            len = 0L;
            for (int i = 0; i < 8; i++) {
                len = (len << 8) | readByteOrThrow(in);
            }
        }
        if (len < 0 || len > maxSize) {
            throw new IOException("WebSocket frame too large: " + len);
        }
        byte[] mask = null;
        if (masked) {
            mask = new byte[4];
            readFully(in, mask);
        }
        byte[] payload = new byte[(int) len];
        readFully(in, payload);
        if (mask != null) {
            for (int i = 0; i < payload.length; i++) {
                payload[i] = (byte) (payload[i] ^ mask[i & 3]);
            }
        }
        return new Frame(opcode, payload);
    }

    private static int readByteOrThrow(InputStream in) throws IOException {
        int b = in.read();
        if (b < 0) throw new EOFException();
        return b;
    }

    private static void readFully(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) throw new EOFException();
            off += n;
        }
    }
}
