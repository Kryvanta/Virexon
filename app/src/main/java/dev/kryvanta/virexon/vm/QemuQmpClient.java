// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Synchronous QEMU Machine Protocol (QMP) client over TCP loopback for ACPI shutdown, pause/resume, and ISO swap.
 */
public final class QemuQmpClient {

    public static final String DEVICE_CD0 = "usbcd0";
    public static final String DEVICE_CD1 = "usbcd1";

    private static final int CONNECT_TIMEOUT_MS = 3000;
    private static final int READ_TIMEOUT_MS = 3000;
    private static final Pattern STATUS_PATTERN = Pattern.compile("\"status\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern DESC_PATTERN = Pattern.compile("\"desc\"\\s*:\\s*\"([^\"]+)\"");
    private static final Object QMP_IO_LOCK = new Object();

    private final String host;
    private final int port;

    public QemuQmpClient(int port) {
        this("127.0.0.1", port);
    }

    public QemuQmpClient(String host, int port) {
        this.host = host;
        this.port = port;
    }

    public String execute(String command, Map<String, Object> arguments) throws IOException {
        if (port <= 0) {
            throw new IOException("Invalid QMP port: " + port);
        }
        synchronized (QMP_IO_LOCK) {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
                socket.setSoTimeout(READ_TIMEOUT_MS);

                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                OutputStream out = socket.getOutputStream();

                String greeting = reader.readLine();
                if (greeting == null || !greeting.contains("QMP")) {
                    throw new IOException("Unexpected QMP greeting: " + greeting);
                }

                writeCommand(out, "qmp_capabilities", null);
                readReturnResponse(reader);

                writeCommand(out, command, arguments);
                return readReturnResponse(reader);
            }
        }
    }

    public void systemPowerdown() throws IOException {
        execute("system_powerdown", null);
    }

    public void systemReset() throws IOException {
        execute("system_reset", null);
    }

    public void pauseVm() throws IOException {
        execute("stop", null);
    }

    public void resumeVm() throws IOException {
        execute("cont", null);
    }

    public String queryStatus() throws IOException {
        String resp = execute("query-status", null);
        Matcher m = STATUS_PATTERN.matcher(resp);
        return m.find() ? m.group(1) : "";
    }

    /** Ejects media from the QEMU optical qdev id (e.g. {@link #DEVICE_CD0}). */
    public void ejectMedia(String qdevId) throws IOException {
        java.util.LinkedHashMap<String, Object> args = new java.util.LinkedHashMap<>();
        args.put("id", qdevId);
        args.put("force", Boolean.TRUE);
        execute("eject", args);
    }

    /** Inserts or swaps an ISO on the QEMU optical qdev id (e.g. {@link #DEVICE_CD0}). */
    public void changeMedia(String qdevId, String isoPath) throws IOException {
        java.util.LinkedHashMap<String, Object> args = new java.util.LinkedHashMap<>();
        args.put("id", qdevId);
        args.put("filename", isoPath);
        args.put("format", "raw");
        execute("blockdev-change-medium", args);
    }

    private static void writeCommand(OutputStream out, String command, Map<String, Object> arguments)
            throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"execute\":\"").append(VmHttpUtils.escapeJson(command)).append('"');
        if (arguments != null && !arguments.isEmpty()) {
            sb.append(",\"arguments\":{");
            boolean first = true;
            for (Map.Entry<String, Object> entry : arguments.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                sb.append('"').append(VmHttpUtils.escapeJson(entry.getKey())).append("\":");
                Object val = entry.getValue();
                if (val instanceof Boolean || val instanceof Number) {
                    sb.append(val.toString());
                } else {
                    sb.append('"').append(VmHttpUtils.escapeJson(String.valueOf(val))).append('"');
                }
            }
            sb.append('}');
        }
        sb.append("}\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private static String readReturnResponse(BufferedReader reader) throws IOException {
        for (int i = 0; i < 16; i++) {
            String line = reader.readLine();
            if (line == null) {
                throw new IOException("QMP connection closed before response");
            }
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.contains("\"event\"")) {
                continue;
            }
            if (trimmed.contains("\"error\"")) {
                Matcher dm = DESC_PATTERN.matcher(trimmed);
                throw new IOException("QMP error: " + (dm.find() ? dm.group(1) : trimmed));
            }
            if (trimmed.contains("\"return\"")) {
                return trimmed;
            }
        }
        throw new IOException("No QMP return payload received");
    }
}
