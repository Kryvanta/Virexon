// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Shared HTTP parsing and escaping utilities for embedded Virexon servers.
 */
final class VmHttpUtils {

    private static final int MAX_HEADER_COUNT = 64;

    private VmHttpUtils() {}

    static String readLineCrlf(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int prev = -1;
        while (bos.size() < maxBytes) {
            int b = in.read();
            if (b < 0) {
                if (bos.size() == 0) return null;
                break;
            }
            if (b == '\n') {
                byte[] arr = bos.toByteArray();
                int len = (prev == '\r' && arr.length > 0) ? arr.length - 1 : arr.length;
                return new String(arr, 0, len, StandardCharsets.UTF_8);
            }
            bos.write(b);
            prev = b;
        }
        return bos.toString(StandardCharsets.UTF_8.name());
    }

    static Map<String, String> readHeaders(InputStream in, int maxLineBytes) throws IOException {
        Map<String, String> headers = new HashMap<>();
        for (int count = 0; count < MAX_HEADER_COUNT; count++) {
            String hLine = readLineCrlf(in, maxLineBytes);
            if (hLine == null || hLine.isEmpty()) {
                break;
            }
            int colon = hLine.indexOf(':');
            if (colon > 0) {
                headers.put(
                        hLine.substring(0, colon).trim().toLowerCase(Locale.US),
                        hLine.substring(colon + 1).trim()
                );
            }
        }
        return headers;
    }

    static void writeResponse(
            OutputStream out,
            int code,
            String reason,
            String contentType,
            String extraHeaderLine,
            byte[] body,
            boolean headOnly
    ) throws IOException {
        StringBuilder hdr = new StringBuilder();
        hdr.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n");
        hdr.append("Content-Type: ").append(contentType).append("\r\n");
        if (extraHeaderLine != null && !extraHeaderLine.isEmpty()) {
            hdr.append(extraHeaderLine).append("\r\n");
        }
        hdr.append("Content-Length: ").append(body.length).append("\r\n");
        hdr.append("Connection: close\r\n\r\n");
        out.write(hdr.toString().getBytes(StandardCharsets.US_ASCII));
        if (!headOnly && body.length > 0) {
            out.write(body);
        }
        out.flush();
    }

    static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    static String escapeXml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }

    static String escapeJson(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\': sb.append("\\\\"); break;
                case '"': sb.append("\\\""); break;
                case '\r': sb.append("\\r"); break;
                case '\n': sb.append("\\n"); break;
                case '\t': sb.append("\\t"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                    break;
            }
        }
        return sb.toString();
    }

    static void closeQuietly(Socket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }
}
