// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Lightweight loopback HTTP/WebDAV Class 2 shared folder server for Android <-> Windows VM file transfer.
 * Accessible from QEMU user-mode NAT guests at http://10.0.2.2:<port>/.
 */
public final class VmWebDavServer {

    private static final Logger LOG = Logger.getLogger(VmWebDavServer.class.getName());

    public static final int DEFAULT_PORT = 18080;
    private static final int IO_BUFFER_SIZE = 32 * 1024;
    private static final int MAX_HEADER_BYTES = 32 * 1024;
    private static final int MAX_WORKERS = 16;

    private final File rootDir;
    private final int preferredPort;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private ExecutorService clientPool;
    private volatile int boundPort = -1;

    public VmWebDavServer(File rootDir) {
        this(rootDir, DEFAULT_PORT);
    }

    public VmWebDavServer(File rootDir, int preferredPort) {
        this.rootDir = rootDir;
        this.preferredPort = preferredPort;
    }

    public File getRootDir() {
        return rootDir;
    }

    public int getPort() {
        return boundPort;
    }

    public String getGuestUrl() {
        return boundPort > 0 ? ("http://10.0.2.2:" + boundPort + "/") : "";
    }

    public synchronized void start() throws IOException {
        if (running.get()) {
            return;
        }
        if (!rootDir.exists() && !rootDir.mkdirs()) {
            throw new IOException("Cannot create shared directory: " + rootDir.getAbsolutePath());
        }
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        try {
            serverSocket = new ServerSocket(preferredPort, 16, loopback);
        } catch (IOException busy) {
            serverSocket = new ServerSocket(0, 16, loopback);
        }
        boundPort = serverSocket.getLocalPort();
        running.set(true);
        clientPool = Executors.newFixedThreadPool(MAX_WORKERS, r -> {
            Thread t = new Thread(r, "VirexonWebDavWorker");
            t.setDaemon(true);
            return t;
        });
        acceptThread = new Thread(this::acceptLoop, "VirexonWebDavAccept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public synchronized void stop() {
        running.set(false);
        boundPort = -1;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException e) {
                LOG.log(Level.FINE, "Closing WebDAV server socket", e);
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
            if (ss == null || ss.isClosed()) {
                break;
            }
            try {
                Socket client = ss.accept();
                client.setSoTimeout(20_000);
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
                if (!running.get()) {
                    break;
                }
                LOG.log(Level.WARNING, "WebDAV accept error", e);
            }
        }
    }

    private void handleClient(Socket socket) {
        try (Socket s = socket;
             BufferedInputStream in = new BufferedInputStream(s.getInputStream(), IO_BUFFER_SIZE);
             OutputStream out = s.getOutputStream()) {
            String requestLine = VmHttpUtils.readLineCrlf(in, MAX_HEADER_BYTES);
            if (requestLine == null || requestLine.isEmpty()) {
                return;
            }
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                sendTextResponse(out, 400, "Bad Request", "Bad Request");
                return;
            }
            String method = parts[0].toUpperCase(Locale.US);
            String rawTarget = parts[1];
            int qIdx = rawTarget.indexOf('?');
            String rawPath = qIdx >= 0 ? rawTarget.substring(0, qIdx) : rawTarget;

            Map<String, String> headers = VmHttpUtils.readHeaders(in, MAX_HEADER_BYTES);

            long contentLength = 0L;
            String clVal = headers.get("content-length");
            if (clVal != null) {
                try {
                    contentLength = Math.max(0L, Long.parseLong(clVal));
                } catch (NumberFormatException ignored) {
                    sendTextResponse(out, 400, "Bad Request", "Invalid Content-Length");
                    return;
                }
            }
            boolean isChunked = "chunked".equalsIgnoreCase(headers.get("transfer-encoding"));

            if ("100-continue".equalsIgnoreCase(headers.get("expect"))) {
                out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                out.flush();
            }

            if ("OPTIONS".equals(method)) {
                discardRequestBody(in, isChunked, contentLength);
                sendOptions(out);
                return;
            }

            File target = resolveSafePath(rootDir, rawPath);
            if (target == null) {
                sendTextResponse(out, 403, "Forbidden", "Access denied");
                return;
            }

            switch (method) {
                case "PROPFIND":
                    discardRequestBody(in, isChunked, contentLength);
                    handlePropfind(out, rawPath, target, headers.getOrDefault("depth", "1"));
                    break;
                case "PROPPATCH":
                    discardRequestBody(in, isChunked, contentLength);
                    handleProppatch(out, rawPath, target);
                    break;
                case "LOCK":
                    discardRequestBody(in, isChunked, contentLength);
                    handleLock(out, target);
                    break;
                case "UNLOCK":
                    discardRequestBody(in, isChunked, contentLength);
                    sendNoContent(out);
                    break;
                case "MOVE":
                case "COPY":
                    discardRequestBody(in, isChunked, contentLength);
                    handleMoveOrCopy(out, target, headers, "MOVE".equals(method));
                    break;
                case "GET":
                case "HEAD":
                    discardRequestBody(in, isChunked, contentLength);
                    handleGetOrHead(out, target, rawPath, headers.get("range"), "HEAD".equals(method));
                    break;
                case "PUT":
                    handlePut(in, out, target, isChunked, contentLength);
                    break;
                case "MKCOL":
                    discardRequestBody(in, isChunked, contentLength);
                    handleMkcol(out, target);
                    break;
                case "DELETE":
                    discardRequestBody(in, isChunked, contentLength);
                    handleDelete(out, target);
                    break;
                default:
                    sendTextResponse(out, 405, "Method Not Allowed", "Unsupported method: " + method);
                    break;
            }
        } catch (IOException e) {
            if (running.get()) {
                LOG.log(Level.FINE, "WebDAV client session ended", e);
            }
        }
    }

    /**
     * Resolves an HTTP path safely under rootDir; returns null if traversal or escape is detected.
     */
    public static File resolveSafePath(File rootDir, String rawPath) {
        if (rootDir == null || rawPath == null) {
            return null;
        }
        try {
            String decoded = URLDecoder.decode(rawPath.replace("+", "%2B"), StandardCharsets.UTF_8.name());
            if (decoded.indexOf('\0') >= 0) {
                return null;
            }
            String rel = decoded;
            while (rel.startsWith("/")) {
                rel = rel.substring(1);
            }
            if (rel.isEmpty()) {
                return rootDir.getCanonicalFile();
            }
            for (String segment : rel.split("/")) {
                if (segment.equals("..") || segment.equals(".")) {
                    return null;
                }
            }
            File rootCanonical = rootDir.getCanonicalFile();
            File candidate = new File(rootCanonical, rel).getCanonicalFile();
            String rootPrefix = rootCanonical.getPath();
            if (!rootPrefix.endsWith(File.separator)) {
                rootPrefix = rootPrefix + File.separator;
            }
            String candPath = candidate.getPath();
            if (candPath.equals(rootCanonical.getPath()) || candPath.startsWith(rootPrefix)) {
                return candidate;
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    private void sendOptions(OutputStream out) throws IOException {
        String hdr = "HTTP/1.1 200 OK\r\n"
                + "DAV: 1, 2\r\n"
                + "MS-Author-Via: DAV\r\n"
                + "Accept-Ranges: bytes\r\n"
                + "Allow: OPTIONS, GET, HEAD, PUT, DELETE, MKCOL, PROPFIND, PROPPATCH, LOCK, UNLOCK, MOVE, COPY\r\n"
                + "Content-Length: 0\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private void handleGetOrHead(OutputStream out, File target, String rawPath, String rangeHeader, boolean headOnly)
            throws IOException {
        if (!target.exists()) {
            sendTextResponse(out, 404, "Not Found", "Not found");
            return;
        }
        if (target.isDirectory()) {
            byte[] html = buildDirectoryHtml(target, rawPath).getBytes(StandardCharsets.UTF_8);
            writeBytesResponse(out, 200, "OK", "text/html; charset=utf-8", html, headOnly);
            return;
        }

        long totalLen = target.length();
        long start = 0L;
        long end = totalLen > 0 ? totalLen - 1 : -1;
        boolean partial = false;

        if (rangeHeader != null && rangeHeader.toLowerCase(Locale.US).startsWith("bytes=") && totalLen > 0) {
            String spec = rangeHeader.substring("bytes=".length()).trim();
            int comma = spec.indexOf(',');
            if (comma >= 0) spec = spec.substring(0, comma).trim();
            int dash = spec.indexOf('-');
            if (dash >= 0) {
                try {
                    String sPart = spec.substring(0, dash).trim();
                    String ePart = spec.substring(dash + 1).trim();
                    if (sPart.isEmpty() && !ePart.isEmpty()) {
                        long suffix = Long.parseLong(ePart);
                        if (suffix > 0L) {
                            start = Math.max(0L, totalLen - suffix);
                            end = totalLen - 1;
                            partial = true;
                        }
                    } else if (!sPart.isEmpty()) {
                        start = Long.parseLong(sPart);
                        end = ePart.isEmpty() ? (totalLen - 1) : Math.min(totalLen - 1, Long.parseLong(ePart));
                        partial = start >= 0 && start <= end && start < totalLen;
                    }
                    if (!partial) {
                        String hdr = "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */" + totalLen
                                + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                        out.flush();
                        return;
                    }
                } catch (NumberFormatException ignored) {
                    partial = false;
                }
            }
        }

        long sendLen = partial ? (end - start + 1) : totalLen;
        StringBuilder hdr = new StringBuilder();
        hdr.append("HTTP/1.1 ").append(partial ? "206 Partial Content" : "200 OK").append("\r\n");
        hdr.append("Content-Type: ").append(guessContentType(target.getName())).append("\r\n");
        hdr.append("Accept-Ranges: bytes\r\n");
        if (partial) {
            hdr.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(totalLen).append("\r\n");
        }
        hdr.append("Content-Length: ").append(sendLen).append("\r\n");
        hdr.append("Connection: close\r\n\r\n");
        out.write(hdr.toString().getBytes(StandardCharsets.US_ASCII));

        if (!headOnly && sendLen > 0) {
            byte[] buf = new byte[IO_BUFFER_SIZE];
            if (partial && start > 0) {
                try (RandomAccessFile raf = new RandomAccessFile(target, "r")) {
                    raf.seek(start);
                    long rem = sendLen;
                    while (rem > 0) {
                        int n = raf.read(buf, 0, (int) Math.min(buf.length, rem));
                        if (n < 0) break;
                        out.write(buf, 0, n);
                        rem -= n;
                    }
                }
            } else {
                try (FileInputStream fis = new FileInputStream(target)) {
                    long rem = sendLen;
                    while (rem > 0) {
                        int n = fis.read(buf, 0, (int) Math.min(buf.length, rem));
                        if (n < 0) break;
                        out.write(buf, 0, n);
                        rem -= n;
                    }
                }
            }
        }
        out.flush();
    }

    private void handlePut(InputStream in, OutputStream out, File target, boolean isChunked, long contentLength)
            throws IOException {
        if (target.isDirectory()) {
            sendTextResponse(out, 405, "Method Not Allowed", "Target is a directory");
            return;
        }
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            sendTextResponse(out, 500, "Internal Server Error", "Cannot create directory");
            return;
        }
        boolean existed = target.exists();
        File staged = new File(parent, target.getName() + ".virexon_put_" + UUID.randomUUID());
        byte[] buf = new byte[IO_BUFFER_SIZE];
        try {
            try (FileOutputStream fos = new FileOutputStream(staged, false)) {
                if (isChunked) {
                    copyChunkedBody(in, fos, buf);
                } else {
                    long remaining = contentLength;
                    while (remaining > 0) {
                        int chunk = (int) Math.min(buf.length, remaining);
                        int n = in.read(buf, 0, chunk);
                        if (n < 0) {
                            throw new EOFException("Unexpected EOF during PUT");
                        }
                        fos.write(buf, 0, n);
                        remaining -= n;
                    }
                }
                fos.flush();
            }
            if (existed) {
                File backup = new File(parent, target.getName() + ".virexon_bak_" + UUID.randomUUID());
                if (!target.renameTo(backup)) {
                    throw new IOException("Failed to stage existing file for PUT");
                }
                if (!staged.renameTo(target)) {
                    backup.renameTo(target);
                    throw new IOException("Failed to replace existing file on PUT");
                }
                backup.delete();
            } else if (!staged.renameTo(target)) {
                throw new IOException("Failed to activate PUT target");
            }
        } finally {
            if (staged.exists()) {
                staged.delete();
            }
        }
        if (existed) {
            sendNoContent(out);
        } else {
            sendTextResponse(out, 201, "Created", "Created");
        }
    }

    private void handleMkcol(OutputStream out, File target) throws IOException {
        if (target.exists()) {
            sendTextResponse(out, 405, "Method Not Allowed", "Already exists");
            return;
        }
        if (target.mkdirs()) {
            sendTextResponse(out, 201, "Created", "Created");
        } else {
            sendTextResponse(out, 500, "Internal Server Error", "Cannot create collection");
        }
    }

    private void handleDelete(OutputStream out, File target) throws IOException {
        if (target.equals(rootDir.getCanonicalFile())) {
            sendTextResponse(out, 403, "Forbidden", "Cannot delete root directory");
            return;
        }
        if (!target.exists()) {
            sendTextResponse(out, 404, "Not Found", "Not found");
            return;
        }
        QemuRuntimeInstaller.deleteTreeNoFollow(target);
        if (target.exists()) {
            sendTextResponse(out, 500, "Internal Server Error", "Delete failed");
        } else {
            sendNoContent(out);
        }
    }

    private void handleLock(OutputStream out, File target) throws IOException {
        if (!target.exists()) {
            File parent = target.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            try (FileOutputStream fos = new FileOutputStream(target, false)) {
                fos.flush();
            }
        }
        String token = "opaquelocktoken:" + UUID.randomUUID();
        String xml = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<D:prop xmlns:D=\"DAV:\">\n"
                + "  <D:lockdiscovery>\n"
                + "    <D:activelock>\n"
                + "      <D:locktype><D:write/></D:locktype>\n"
                + "      <D:lockscope><D:exclusive/></D:lockscope>\n"
                + "      <D:depth>0</D:depth>\n"
                + "      <D:timeout>Second-3600</D:timeout>\n"
                + "      <D:locktoken><D:href>" + token + "</D:href></D:locktoken>\n"
                + "    </D:activelock>\n"
                + "  </D:lockdiscovery>\n"
                + "</D:prop>\n";
        byte[] bytes = xml.getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: application/xml; charset=utf-8\r\n"
                + "Lock-Token: <" + token + ">\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.write(bytes);
        out.flush();
    }

    private void handleProppatch(OutputStream out, String rawPath, File target) throws IOException {
        if (!target.exists()) {
            sendTextResponse(out, 404, "Not Found", "Not found");
            return;
        }
        String cleanHref = (rawPath == null || rawPath.isEmpty()) ? "/" : rawPath;
        String xml = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<D:multistatus xmlns:D=\"DAV:\">\n"
                + "  <D:response>\n"
                + "    <D:href>" + escapeXml(cleanHref) + "</D:href>\n"
                + "    <D:propstat><D:prop/><D:status>HTTP/1.1 200 OK</D:status></D:propstat>\n"
                + "  </D:response>\n"
                + "</D:multistatus>\n";
        writeBytesResponse(out, 207, "Multi-Status", "application/xml; charset=utf-8",
                xml.getBytes(StandardCharsets.UTF_8), false);
    }

    private void handleMoveOrCopy(OutputStream out, File src, Map<String, String> headers, boolean isMove)
            throws IOException {
        if (!src.exists()) {
            sendTextResponse(out, 404, "Not Found", "Source not found");
            return;
        }
        if (src.getCanonicalFile().equals(rootDir.getCanonicalFile())) {
            sendTextResponse(out, 403, "Forbidden", "Cannot move or copy root");
            return;
        }
        String destHeader = headers.get("destination");
        if (destHeader == null || destHeader.trim().isEmpty()) {
            sendTextResponse(out, 400, "Bad Request", "Missing Destination header");
            return;
        }
        String destPath = extractDestinationPath(destHeader.trim());
        File dst = resolveSafePath(rootDir, destPath);
        if (dst == null) {
            sendTextResponse(out, 403, "Forbidden", "Destination outside root");
            return;
        }
        if (src.getCanonicalFile().equals(dst.getCanonicalFile())) {
            sendTextResponse(out, 403, "Forbidden", "Source and destination are identical");
            return;
        }
        String srcPrefix = src.getCanonicalPath() + File.separator;
        if (src.isDirectory() && dst.getCanonicalPath().startsWith(srcPrefix)) {
            sendTextResponse(out, 403, "Forbidden", "Cannot move or copy directory into itself");
            return;
        }

        boolean overwrite = !"F".equalsIgnoreCase(headers.getOrDefault("overwrite", "T"));
        boolean existed = dst.exists();
        if (existed && !overwrite) {
            sendTextResponse(out, 412, "Precondition Failed", "Destination already exists");
            return;
        }
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            sendTextResponse(out, 500, "Internal Server Error", "Cannot create destination parent");
            return;
        }

        if (isMove && !existed && src.renameTo(dst)) {
            sendTextResponse(out, 201, "Created", "Created");
            return;
        }

        // Stage into a sibling temp path first so existing dst is never lost if copy fails mid-flight.
        String suffix = ".virexon_tmp_" + UUID.randomUUID();
        File staged = new File(parent, dst.getName() + suffix);
        File backup = existed ? new File(parent, dst.getName() + ".virexon_bak_" + UUID.randomUUID()) : null;
        try {
            copyRecursive(src, staged);
            if (backup != null && !dst.renameTo(backup)) {
                throw new IOException("Failed to stage existing destination for replacement");
            }
            if (!staged.renameTo(dst)) {
                if (backup != null) {
                    backup.renameTo(dst);
                }
                throw new IOException("Failed to activate destination");
            }
            if (backup != null) {
                QemuRuntimeInstaller.deleteTreeNoFollow(backup);
            }
            if (isMove) {
                QemuRuntimeInstaller.deleteTreeNoFollow(src);
            }
        } finally {
            if (staged.exists()) {
                QemuRuntimeInstaller.deleteTreeNoFollow(staged);
            }
        }

        if (existed) {
            sendNoContent(out);
        } else {
            sendTextResponse(out, 201, "Created", "Created");
        }
    }

    private static String extractDestinationPath(String rawDest) {
        if (rawDest.startsWith("http://") || rawDest.startsWith("https://")) {
            try {
                URI uri = URI.create(rawDest);
                String p = uri.getRawPath();
                return (p == null || p.isEmpty()) ? "/" : p;
            } catch (Exception ignored) {
                int schemeEnd = rawDest.indexOf("://");
                int slash = rawDest.indexOf('/', schemeEnd + 3);
                return slash >= 0 ? rawDest.substring(slash) : "/";
            }
        }
        return rawDest;
    }

    private static void copyRecursive(File src, File dst) throws IOException {
        if (Files.isSymbolicLink(src.toPath())) {
            return;
        }
        if (src.isDirectory()) {
            if (!dst.exists() && !dst.mkdirs()) {
                throw new IOException("Cannot create dir: " + dst);
            }
            File[] children = src.listFiles();
            if (children != null) {
                for (File c : children) {
                    copyRecursive(c, new File(dst, c.getName()));
                }
            }
        } else {
            QemuRuntimeInstaller.copyFile(src, dst);
        }
    }

    private void handlePropfind(OutputStream out, String rawPath, File target, String depth) throws IOException {
        if (!target.exists()) {
            sendTextResponse(out, 404, "Not Found", "Not found");
            return;
        }
        String cleanHref = rawPath.isEmpty() ? "/" : rawPath;
        if (!cleanHref.startsWith("/")) {
            cleanHref = "/" + cleanHref;
        }
        if (target.isDirectory() && !cleanHref.endsWith("/")) {
            cleanHref = cleanHref + "/";
        }

        StringBuilder xml = new StringBuilder();
        xml.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n");
        xml.append("<D:multistatus xmlns:D=\"DAV:\">\n");
        appendPropResponse(xml, cleanHref, target);
        if (target.isDirectory() && !"0".equals(depth.trim())) {
            File[] children = target.listFiles();
            if (children != null) {
                for (File child : children) {
                    if (child.getName().startsWith(".")) {
                        continue;
                    }
                    String childHref = cleanHref + encodeSegment(child.getName()) + (child.isDirectory() ? "/" : "");
                    appendPropResponse(xml, childHref, child);
                }
            }
        }
        xml.append("</D:multistatus>\n");

        byte[] payload = xml.toString().getBytes(StandardCharsets.UTF_8);
        writeBytesResponse(out, 207, "Multi-Status", "application/xml; charset=utf-8", payload, false);
    }

    private static void appendPropResponse(StringBuilder xml, String href, File file) {
        xml.append("  <D:response>\n");
        xml.append("    <D:href>").append(escapeXml(href)).append("</D:href>\n");
        xml.append("    <D:propstat>\n");
        xml.append("      <D:prop>\n");
        xml.append("        <D:displayname>").append(escapeXml(file.getName())).append("</D:displayname>\n");
        if (file.isDirectory()) {
            xml.append("        <D:resourcetype><D:collection/></D:resourcetype>\n");
        } else {
            xml.append("        <D:resourcetype/>\n");
            xml.append("        <D:getcontentlength>").append(file.length()).append("</D:getcontentlength>\n");
        }
        xml.append("        <D:getlastmodified>").append(formatHttpDate(file.lastModified())).append("</D:getlastmodified>\n");
        xml.append("      </D:prop>\n");
        xml.append("      <D:status>HTTP/1.1 200 OK</D:status>\n");
        xml.append("    </D:propstat>\n");
        xml.append("  </D:response>\n");
    }

    private static String buildDirectoryHtml(File dir, String rawPath) {
        StringBuilder sb = new StringBuilder();
        sb.append("<!doctype html><html><head><meta charset='utf-8'><title>Virexon Shared</title>");
        sb.append("<style>body{background:#0b0b0e;color:#e5e7eb;font-family:sans-serif;padding:24px;}");
        sb.append("a{color:#60a5fa;text-decoration:none;}table{width:100%;border-collapse:collapse;margin-top:14px;}");
        sb.append("td,th{padding:8px;border-bottom:1px solid #222;text-align:left;}button{background:#2563eb;color:#fff;border:none;padding:8px 14px;border-radius:6px;cursor:pointer;}</style>");
        sb.append("</head><body><h2>Virexon Shared Folder: ").append(escapeXml(rawPath)).append("</h2>");
        sb.append("<div><input id='f' type='file'><button onclick='up()'>Upload to Phone</button> <span id='s'></span></div>");
        sb.append("<script>async function up(){const i=document.getElementById('f');if(!i.files.length)return;const f=i.files[0];document.getElementById('s').textContent='Uploading...';const u=location.pathname.replace(/\\/?$/,'/')+encodeURIComponent(f.name);const r=await fetch(u,{method:'PUT',body:f});if(r.ok)location.reload();else document.getElementById('s').textContent='Error '+r.status;}</script>");
        sb.append("<table><tr><th>Name</th><th>Size</th></tr>");
        if (!"/".equals(rawPath)) {
            sb.append("<tr><td><a href='../'>../</a></td><td>-</td></tr>");
        }
        File[] children = dir.listFiles();
        if (children != null) {
            for (File c : children) {
                if (c.getName().startsWith(".")) continue;
                String href = encodeSegment(c.getName()) + (c.isDirectory() ? "/" : "");
                sb.append("<tr><td><a href='").append(escapeXml(href)).append("'>")
                        .append(escapeXml(c.getName())).append(c.isDirectory() ? "/" : "")
                        .append("</a></td><td>").append(c.isDirectory() ? "DIR" : (c.length() + " B")).append("</td></tr>");
            }
        }
        sb.append("</table></body></html>");
        return sb.toString();
    }

    private static void sendNoContent(OutputStream out) throws IOException {
        out.write("HTTP/1.1 204 No Content\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                .getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private static void sendTextResponse(OutputStream out, int code, String reason, String body) throws IOException {
        byte[] bytes = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
        writeBytesResponse(out, code, reason, "text/plain; charset=utf-8", bytes, false);
    }

    private static void writeBytesResponse(
            OutputStream out,
            int code,
            String reason,
            String contentType,
            byte[] body,
            boolean headOnly
    ) throws IOException {
        VmHttpUtils.writeResponse(out, code, reason, contentType, null, body, headOnly);
    }

    private static void closeQuietly(Socket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void copyChunkedBody(InputStream in, OutputStream out, byte[] buf) throws IOException {
        while (true) {
            String sizeLine = VmHttpUtils.readLineCrlf(in, MAX_HEADER_BYTES);
            if (sizeLine == null) {
                throw new EOFException("Unexpected EOF in chunk header");
            }
            int semi = sizeLine.indexOf(';');
            String hex = (semi >= 0 ? sizeLine.substring(0, semi) : sizeLine).trim();
            if (hex.isEmpty()) continue;
            final long chunkSize;
            try {
                chunkSize = Long.parseLong(hex, 16);
            } catch (NumberFormatException nfe) {
                throw new IOException("Malformed chunk size: " + hex, nfe);
            }
            if (chunkSize < 0L) {
                throw new IOException("Negative chunk size: " + chunkSize);
            }
            if (chunkSize == 0L) {
                while (true) {
                    String trailer = VmHttpUtils.readLineCrlf(in, MAX_HEADER_BYTES);
                    if (trailer == null || trailer.isEmpty()) break;
                }
                break;
            }
            long rem = chunkSize;
            while (rem > 0) {
                int n = in.read(buf, 0, (int) Math.min(buf.length, rem));
                if (n < 0) {
                    throw new EOFException("Unexpected EOF in chunk payload");
                }
                out.write(buf, 0, n);
                rem -= n;
            }
            VmHttpUtils.readLineCrlf(in, MAX_HEADER_BYTES);
        }
    }

    private static void discardRequestBody(InputStream in, boolean isChunked, long contentLength) throws IOException {
        if (isChunked) {
            byte[] scratch = new byte[4096];
            copyChunkedBody(in, new OutputStream() {
                @Override public void write(int b) {}
                @Override public void write(byte[] b, int off, int len) {}
            }, scratch);
            return;
        }
        long remaining = contentLength;
        byte[] buf = new byte[4096];
        while (remaining > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, remaining));
            if (n < 0) break;
            remaining -= n;
        }
    }

    private static String encodeSegment(String name) {
        try {
            return URLEncoder.encode(name, StandardCharsets.UTF_8.name()).replace("+", "%20");
        } catch (Exception e) {
            return name;
        }
    }

    private static String escapeXml(String s) {
        return VmHttpUtils.escapeXml(s);
    }

    private static String formatHttpDate(long epochMs) {
        return DateTimeFormatter.RFC_1123_DATE_TIME.format(
                Instant.ofEpochMilli(epochMs).atZone(ZoneOffset.UTC)
        );
    }

    private static String guessContentType(String name) {
        String lower = name.toLowerCase(Locale.US);
        if (lower.endsWith(".txt") || lower.endsWith(".log")) return "text/plain; charset=utf-8";
        if (lower.endsWith(".json")) return "application/json; charset=utf-8";
        if (lower.endsWith(".xml")) return "application/xml; charset=utf-8";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        return "application/octet-stream";
    }
}
