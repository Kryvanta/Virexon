// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Embedded HTTP + MJPEG Laptop Mode server with per-session 6-digit PIN authentication and QMP power bridge.
 */
public final class VmLaptopWebServer {

    private static final Logger LOG = Logger.getLogger(VmLaptopWebServer.class.getName());

    public static final int DEFAULT_PORT = 8766;
    private static final String MJPEG_BOUNDARY = "virexonframe";
    private static final int MAX_BODY_BYTES = 128 * 1024;
    private static final int MAX_WORKERS = 12;

    public interface InputBridge {
        void onPointer(int mask, int x, int y);
        void onScroll(int x, int y, boolean scrollUp);
        void onKey(boolean down, int keysym);
        void onClipboard(String text);
    }

    public interface PowerBridge {
        void onAcpiShutdown();
        void onPauseResume(boolean pause);
        void onReset();
    }

    private final int preferredPort;
    private final InputBridge inputBridge;
    private final String webDavHintUrl;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger activeStreams = new AtomicInteger(0);
    private final Object frameLock = new Object();
    private final SecureRandom secureRandom = new SecureRandom();

    private volatile PowerBridge powerBridge;
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private ExecutorService clientPool;
    private volatile int boundPort = -1;
    private volatile String pairingPin = "";
    private byte[] latestJpeg = null;
    private long frameSeq = 0L;
    private volatile int fbWidth = 0;
    private volatile int fbHeight = 0;

    public VmLaptopWebServer(InputBridge inputBridge, String webDavHintUrl) {
        this(DEFAULT_PORT, inputBridge, webDavHintUrl);
    }

    public VmLaptopWebServer(int preferredPort, InputBridge inputBridge, String webDavHintUrl) {
        this.preferredPort = preferredPort;
        this.inputBridge = inputBridge;
        this.webDavHintUrl = webDavHintUrl != null ? webDavHintUrl : "";
    }

    public void setPowerBridge(PowerBridge powerBridge) {
        this.powerBridge = powerBridge;
    }

    public int getPort() {
        return boundPort;
    }

    public String getPairingPin() {
        return pairingPin;
    }

    public boolean isRunning() {
        return running.get() && boundPort > 0;
    }

    public boolean hasActiveStreams() {
        return activeStreams.get() > 0;
    }

    public String getLanUrl() {
        return boundPort > 0 ? ("http://" + findLanIpv4Address() + ":" + boundPort + "/") : "";
    }

    public String getAuthenticatedLanUrl() {
        return boundPort > 0 ? (getLanUrl() + "?pin=" + pairingPin) : "";
    }

    public void offerJpegFrame(byte[] jpegBytes, int width, int height) {
        if (jpegBytes == null || jpegBytes.length == 0) return;
        synchronized (frameLock) {
            latestJpeg = jpegBytes;
            fbWidth = width;
            fbHeight = height;
            frameSeq++;
            frameLock.notifyAll();
        }
    }

    public synchronized void start() throws IOException {
        if (running.get()) {
            return;
        }
        try {
            serverSocket = new ServerSocket(preferredPort);
        } catch (IOException busy) {
            LOG.log(Level.INFO, "Preferred port busy, binding ephemeral port", busy);
            serverSocket = new ServerSocket(0);
        }
        boundPort = serverSocket.getLocalPort();
        pairingPin = String.format(Locale.US, "%06d", secureRandom.nextInt(1_000_000));
        running.set(true);
        clientPool = Executors.newFixedThreadPool(MAX_WORKERS, r -> {
            Thread t = new Thread(r, "VirexonLaptopWeb");
            t.setDaemon(true);
            return t;
        });
        acceptThread = new Thread(this::acceptLoop, "VirexonLaptopAccept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public synchronized void stop() {
        running.set(false);
        boundPort = -1;
        pairingPin = "";
        synchronized (frameLock) {
            frameLock.notifyAll();
        }
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException e) {
                LOG.log(Level.FINE, "Closing Laptop server socket", e);
            }
            serverSocket = null;
        }
        if (clientPool != null) {
            clientPool.shutdownNow();
            clientPool = null;
        }
    }

    private void acceptLoop() {
        while (running.get()) {
            ServerSocket ss = serverSocket;
            if (ss == null || ss.isClosed()) break;
            try {
                Socket client = ss.accept();
                client.setTcpNoDelay(true);
                client.setSoTimeout(15_000);
                ExecutorService pool = clientPool;
                if (pool != null && !pool.isShutdown()) {
                    try {
                        pool.execute(() -> handleClient(client));
                    } catch (RejectedExecutionException rejected) {
                        closeQuietly(client);
                    }
                } else {
                    closeQuietly(client);
                }
            } catch (IOException e) {
                if (!running.get()) break;
                LOG.log(Level.WARNING, "Laptop Mode accept error", e);
            }
        }
    }

    private void handleClient(Socket socket) {
        try (Socket s = socket;
             BufferedInputStream in = new BufferedInputStream(s.getInputStream(), 8192);
             OutputStream out = s.getOutputStream()) {
            String reqLine = VmHttpUtils.readLineCrlf(in, 16 * 1024);
            if (reqLine == null || reqLine.isEmpty()) return;
            String[] parts = reqLine.split(" ");
            if (parts.length < 2) return;
            String method = parts[0].toUpperCase(Locale.US);
            String fullTarget = parts[1];
            int qIdx = fullTarget.indexOf('?');
            String path = qIdx >= 0 ? fullTarget.substring(0, qIdx) : fullTarget;
            String query = qIdx >= 0 ? fullTarget.substring(qIdx + 1) : "";
            Map<String, String> queryMap = parseQuery(query);

            Map<String, String> headers = VmHttpUtils.readHeaders(in, 16 * 1024);

            int contentLength = 0;
            String clHeader = headers.get("content-length");
            if (clHeader != null) {
                try {
                    contentLength = Math.max(0, Math.min(MAX_BODY_BYTES, Integer.parseInt(clHeader)));
                } catch (NumberFormatException e) {
                    LOG.log(Level.FINE, "Malformed Content-Length: " + clHeader, e);
                }
            }

            boolean authorized = isAuthorized(queryMap, headers);

            if ("GET".equals(method) && "/".equals(path)) {
                if (!authorized) {
                    byte[] loginHtml = buildPinLoginHtml().getBytes(StandardCharsets.UTF_8);
                    writeResponse(out, 200, "OK", "text/html; charset=utf-8", null, loginHtml);
                    return;
                }
                String setCookie = "virexon_pin=" + pairingPin + "; HttpOnly; SameSite=Strict; Path=/";
                byte[] html = buildViewerHtml(webDavHintUrl).getBytes(StandardCharsets.UTF_8);
                writeResponse(out, 200, "OK", "text/html; charset=utf-8", setCookie, html);
                return;
            }

            if (!authorized) {
                writeResponse(out, 401, "Unauthorized", "text/plain; charset=utf-8", null,
                        "PIN required".getBytes(StandardCharsets.UTF_8));
                return;
            }

            if ("GET".equals(method) && "/api/status".equals(path)) {
                String json = "{\"width\":" + fbWidth + ",\"height\":" + fbHeight
                        + ",\"port\":" + boundPort + ",\"webdav\":\"" + VmHttpUtils.escapeJson(webDavHintUrl) + "\"}";
                writeResponse(out, 200, "OK", "application/json; charset=utf-8", null,
                        json.getBytes(StandardCharsets.UTF_8));
            } else if ("GET".equals(method) && "/stream.mjpg".equals(path)) {
                s.setSoTimeout(0);
                streamMjpeg(out);
            } else if ("POST".equals(method) && "/api/input".equals(path)) {
                byte[] bodyBytes = readFixedBytes(in, contentLength);
                dispatchInput(queryMap, new String(bodyBytes, StandardCharsets.UTF_8));
                writeResponse(out, 200, "OK", "text/plain", null, new byte[0]);
            } else if ("POST".equals(method) && "/api/power".equals(path)) {
                readFixedBytes(in, contentLength);
                boolean handled = dispatchPower(queryMap.get("op"));
                if (handled) {
                    writeResponse(out, 200, "OK", "text/plain", null, "OK".getBytes(StandardCharsets.UTF_8));
                } else {
                    writeResponse(out, 400, "Bad Request", "text/plain", null,
                            "Unsupported power operation".getBytes(StandardCharsets.UTF_8));
                }
            } else {
                writeResponse(out, 404, "Not Found", "text/plain", null,
                        "Not Found".getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            if (running.get()) {
                LOG.log(Level.FINE, "Laptop Mode client disconnected", e);
            }
        }
    }

    private boolean dispatchPower(String op) {
        PowerBridge pb = powerBridge;
        if (op == null || pb == null) return false;
        switch (op) {
            case "acpi":
                pb.onAcpiShutdown();
                return true;
            case "pause":
                pb.onPauseResume(true);
                return true;
            case "resume":
                pb.onPauseResume(false);
                return true;
            case "reset":
                pb.onReset();
                return true;
            default:
                return false;
        }
    }

    private boolean isAuthorized(Map<String, String> queryMap, Map<String, String> headers) {
        String expected = pairingPin;
        if (expected == null || expected.isEmpty()) return false;
        if (constantTimeEquals(expected, queryMap.get("pin"))) return true;
        if (constantTimeEquals(expected, headers.get("x-virexon-pin"))) return true;
        String cookie = headers.get("cookie");
        if (cookie != null) {
            for (String item : cookie.split(";")) {
                int eq = item.indexOf('=');
                if (eq > 0 && item.substring(0, eq).trim().equals("virexon_pin")) {
                    if (constantTimeEquals(expected, item.substring(eq + 1).trim())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        return MessageDigest.isEqual(
                a.getBytes(StandardCharsets.UTF_8),
                b.getBytes(StandardCharsets.UTF_8)
        );
    }

    private void streamMjpeg(OutputStream out) throws IOException {
        activeStreams.incrementAndGet();
        try {
            String hdr = "HTTP/1.1 200 OK\r\n"
                    + "Cache-Control: no-cache\r\n"
                    + "Pragma: no-cache\r\n"
                    + "Content-Type: multipart/x-mixed-replace; boundary=" + MJPEG_BOUNDARY + "\r\n\r\n";
            out.write(hdr.getBytes(StandardCharsets.US_ASCII));
            out.flush();

            long sentSeq = -1L;
            while (running.get()) {
                byte[] frame;
                synchronized (frameLock) {
                    while (running.get() && (latestJpeg == null || frameSeq == sentSeq)) {
                        try {
                            frameLock.wait(500L);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                    if (!running.get()) return;
                    frame = latestJpeg;
                    sentSeq = frameSeq;
                }
                if (frame != null) {
                    String partHdr = "--" + MJPEG_BOUNDARY + "\r\nContent-Type: image/jpeg\r\nContent-Length: "
                            + frame.length + "\r\n\r\n";
                    out.write(partHdr.getBytes(StandardCharsets.US_ASCII));
                    out.write(frame);
                    out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                }
            }
        } finally {
            activeStreams.decrementAndGet();
        }
    }

    private void dispatchInput(Map<String, String> params, String body) {
        if (inputBridge == null) return;
        String op = params.get("op");
        if (op == null) return;
        switch (op) {
            case "ptr":
                inputBridge.onPointer(parseInt(params.get("m"), 0), parseInt(params.get("x"), 0), parseInt(params.get("y"), 0));
                break;
            case "scroll":
                inputBridge.onScroll(parseInt(params.get("x"), 0), parseInt(params.get("y"), 0), "1".equals(params.get("up")));
                break;
            case "key":
                inputBridge.onKey("1".equals(params.get("down")), parseInt(params.get("ks"), 0));
                break;
            case "clip":
                if (body != null && !body.isEmpty()) {
                    inputBridge.onClipboard(body);
                }
                break;
        }
    }

    public static String findLanIpv4Address() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            for (NetworkInterface nif : Collections.list(ifaces)) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress() && !addr.isLinkLocalAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception e) {
            LOG.log(Level.FINE, "Failed to enumerate network interfaces", e);
        }
        return "127.0.0.1";
    }

    private static String buildPinLoginHtml() {
        return "<!doctype html><html><head><meta charset='utf-8'><title>Virexon Laptop Mode</title>"
                + "<style>body{margin:0;background:#08090c;color:#e5e7eb;font-family:system-ui,sans-serif;display:flex;align-items:center;justify-content:center;height:100vh}"
                + ".box{background:#11131a;border:1px solid #222633;border-radius:12px;padding:24px;width:300px;text-align:center}"
                + "input{width:100%;box-sizing:border-box;background:#181b24;color:#fff;border:1px solid #2d3345;border-radius:8px;padding:10px;font-size:18px;letter-spacing:4px;text-align:center;margin:12px 0}"
                + "button{width:100%;background:#2563eb;color:#fff;border:none;border-radius:8px;padding:10px;font-size:14px;cursor:pointer}</style></head>"
                + "<body><form class='box' method='GET' action='/'>"
                + "<h3>Virexon Pairing PIN</h3><p>Enter the 6-digit PIN shown on your phone.</p>"
                + "<input name='pin' maxlength='6' inputmode='numeric' placeholder='000000' autofocus required>"
                + "<button type='submit'>Connect</button></form></body></html>";
    }

    static String buildViewerHtml(String webDavHintUrl) {
        String davLink = (webDavHintUrl != null && !webDavHintUrl.isEmpty())
                ? " | WebDAV: <code>" + VmHttpUtils.escapeHtml(webDavHintUrl) + "</code>"
                : "";
        return "<!doctype html><html><head><meta charset='utf-8'><title>Virexon Laptop Mode</title>"
                + "<style>body{margin:0;background:#08090c;color:#e5e7eb;font-family:system-ui,sans-serif;display:flex;flex-direction:column;height:100vh}"
                + "#bar{padding:8px 12px;background:#11131a;border-bottom:1px solid #222633;display:flex;flex-wrap:wrap;gap:6px;align-items:center;font-size:12px}"
                + "input{background:#181b24;color:#fff;border:1px solid #2d3345;border-radius:6px;padding:4px 8px;width:180px}"
                + "button{background:#2563eb;color:#fff;border:none;border-radius:6px;padding:4px 9px;cursor:pointer;font-size:12px}"
                + "button.sec{background:#1f2432}button.warn{background:#991b1b}#st{color:#22c55e;margin-left:4px}"
                + "#wrap{flex:1;display:flex;align-items:center;justify-content:center;overflow:hidden}"
                + "img{max-width:100%;max-height:100%;object-fit:contain;user-select:none;cursor:crosshair}</style></head>"
                + "<body><div id='bar'><b>Virexon</b><span id='st'>Connected</span><span>" + davLink + "</span>"
                + "<button class='sec' onclick='cad()'>Ctrl+Alt+Del</button>"
                + "<button class='sec' onclick='combo([0xffeb])'>Win</button>"
                + "<button class='sec' onclick='combo([0xffbf])'>F2</button>"
                + "<button class='sec' onclick='combo([0xffc9])'>F12</button>"
                + "<button class='sec' onclick='pwr(\"pause\")'>Pause</button>"
                + "<button class='sec' onclick='pwr(\"resume\")'>Resume</button>"
                + "<button class='warn' onclick='if(confirm(\"Send ACPI Shutdown?\"))pwr(\"acpi\")'>ACPI Off</button>"
                + "<button class='sec' onclick='fs()'>Fullscreen</button>"
                + "<input id='clip' placeholder='Clipboard to VM...'><button onclick='sendClip()'>Send</button></div>"
                + "<div id='wrap'><img id='vm' src='/stream.mjpg' tabindex='0' draggable='false'></div>"
                + "<script>const img=document.getElementById('vm'),st=document.getElementById('st');let fw=1280,fh=720,lastMove=0;"
                + "async function poll(){try{const r=await fetch('/api/status');if(!r.ok){st.textContent='Auth/Off';st.style.color='#ef4444';return;}const j=await r.json();st.textContent=(j.width||'?')+'x'+(j.height||'?');st.style.color='#22c55e';if(j.width>0){fw=j.width;fh=j.height;}}catch(e){st.textContent='Offline';st.style.color='#ef4444';}}"
                + "setInterval(poll,2000);poll();"
                + "function xy(e){const r=img.getBoundingClientRect();return[Math.max(0,Math.min(fw-1,Math.round((e.clientX-r.left)*fw/r.width))),Math.max(0,Math.min(fh-1,Math.round((e.clientY-r.top)*fh/r.height)))];}"
                + "function post(q,b){fetch('/api/input?'+q,{method:'POST',body:b||''}).catch(()=>{});}"
                + "function pwr(op){fetch('/api/power?op='+op,{method:'POST'}).catch(()=>{});}"
                + "function m(b){return((b&1)?1:0)|((b&4)?2:0)|((b&2)?4:0);}"
                + "img.addEventListener('mousemove',e=>{const now=Date.now();if(now-lastMove<33)return;lastMove=now;const[x,y]=xy(e);post(`op=ptr&m=${m(e.buttons)}&x=${x}&y=${y}`);});"
                + "img.addEventListener('mousedown',e=>{e.preventDefault();img.focus();lastMove=Date.now();const[x,y]=xy(e);post(`op=ptr&m=${m(e.buttons)}&x=${x}&y=${y}`);});"
                + "img.addEventListener('mouseup',e=>{e.preventDefault();lastMove=Date.now();const[x,y]=xy(e);post(`op=ptr&m=${m(e.buttons)}&x=${x}&y=${y}`);});"
                + "img.addEventListener('contextmenu',e=>e.preventDefault());"
                + "img.addEventListener('wheel',e=>{e.preventDefault();const[x,y]=xy(e);post(`op=scroll&x=${x}&y=${y}&up=${e.deltaY<0?1:0}`);},{passive:false});"
                + "const km={'Enter':0xff0d,'Backspace':0xff08,'Tab':0xff09,'Escape':0xff1b,'Delete':0xffff,'ArrowLeft':0xff51,'ArrowUp':0xff52,'ArrowRight':0xff53,'ArrowDown':0xff54,'Home':0xff50,'End':0xff57,'PageUp':0xff55,'PageDown':0xff56,'Shift':0xffe1,'Control':0xffe3,'Alt':0xffe9,'Meta':0xffeb,'F1':0xffbe,'F2':0xffbf,'F3':0xffc0,'F4':0xffc1,'F5':0xffc2,'F6':0xffc3,'F7':0xffc4,'F8':0xffc5,'F9':0xffc6,'F10':0xffc7,'F11':0xffc8,'F12':0xffc9};"
                + "function ks(e){if(km[e.key])return km[e.key];if(e.key.length===1){const c=e.key.charCodeAt(0);if(c>=32&&c<=126)return c;}return 0;}"
                + "window.addEventListener('keydown',e=>{if(document.activeElement===document.getElementById('clip'))return;const k=ks(e);if(k){e.preventDefault();post(`op=key&down=1&ks=${k}`);}});"
                + "window.addEventListener('keyup',e=>{if(document.activeElement===document.getElementById('clip'))return;const k=ks(e);if(k){e.preventDefault();post(`op=key&down=0&ks=${k}`);}});"
                + "function combo(ksList){ksList.forEach(k=>post('op=key&down=1&ks='+k));ksList.slice().reverse().forEach(k=>post('op=key&down=0&ks='+k));}"
                + "function cad(){combo([0xffe3,0xffe9,0xffff]);}"
                + "function fs(){if(!document.fullscreenElement)document.documentElement.requestFullscreen().catch(()=>{});else document.exitFullscreen().catch(()=>{});}"
                + "function sendClip(){const v=document.getElementById('clip').value;if(v)post('op=clip',v);}"
                + "</script></body></html>";
    }

    private static Map<String, String> parseQuery(String query) {
        Map<String, String> out = new HashMap<>();
        if (query == null || query.isEmpty()) return out;
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                try {
                    String k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8.name());
                    String v = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8.name());
                    out.put(k, v);
                } catch (Exception e) {
                    LOG.log(Level.FINE, "Failed to decode query parameter", e);
                }
            }
        }
        return out;
    }

    private static int parseInt(String val, int def) {
        if (val == null) return def;
        try {
            return Integer.parseInt(val);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static void writeResponse(
            OutputStream out,
            int code,
            String reason,
            String type,
            String setCookie,
            byte[] body
    ) throws IOException {
        String extra = (setCookie != null && !setCookie.isEmpty()) ? ("Set-Cookie: " + setCookie) : null;
        VmHttpUtils.writeResponse(out, code, reason, type, extra, body, false);
    }

    private static void closeQuietly(Socket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static byte[] readFixedBytes(InputStream in, int len) throws IOException {
        if (len <= 0) return new byte[0];
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) break;
            off += n;
        }
        if (off == len) return buf;
        byte[] trimmed = new byte[off];
        System.arraycopy(buf, 0, trimmed, 0, off);
        return trimmed;
    }
}
