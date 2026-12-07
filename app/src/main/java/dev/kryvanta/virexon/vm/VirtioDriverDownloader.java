// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Resumable HTTPS downloader for virtio-win.iso into app filesDir/drivers/virtio-win.iso.
 */
public final class VirtioDriverDownloader {

    public static final String VIRTIO_WIN_URL =
            "https://fedorapeople.org/groups/virt/virtio-win/direct-downloads/stable-virtio/virtio-win.iso";

    public interface ProgressListener {
        void onProgress(long downloadedBytes, long totalBytes);
    }

    private VirtioDriverDownloader() {}

    public static File getDestinationFile(Context context) {
        return new File(new File(context.getFilesDir(), "drivers"), "virtio-win.iso");
    }

    public static File downloadIfNeeded(
            Context context,
            AtomicBoolean cancelled,
            ProgressListener listener
    ) throws IOException {
        File dest = getDestinationFile(context);
        if (dest.isFile() && dest.length() > 10L * 1024L * 1024L) {
            return dest;
        }
        File parent = dest.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Cannot create drivers directory");
        }
        File part = new File(parent, dest.getName() + ".part");
        long existingBytes = part.isFile() ? part.length() : 0L;

        HttpURLConnection conn = (HttpURLConnection) new URL(VIRTIO_WIN_URL).openConnection();
        try {
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(30_000);
            conn.setInstanceFollowRedirects(true);
            if (existingBytes > 0L) {
                conn.setRequestProperty("Range", "bytes=" + existingBytes + "-");
            }
            int code = conn.getResponseCode();
            if (code == 416 && existingBytes > 0L) {
                part.delete();
                conn.disconnect();
                conn = (HttpURLConnection) new URL(VIRTIO_WIN_URL).openConnection();
                conn.setConnectTimeout(15_000);
                conn.setReadTimeout(30_000);
                conn.setInstanceFollowRedirects(true);
                existingBytes = 0L;
                code = conn.getResponseCode();
            }
            boolean append = (code == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0L);
            if (!append) {
                existingBytes = 0L;
            }
            if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                throw new IOException("HTTP " + code + " downloading virtio-win.iso");
            }

            long contentLen = conn.getContentLengthLong();
            long totalBytes = (contentLen > 0L) ? (existingBytes + contentLen) : -1L;
            long downloaded = existingBytes;

            byte[] buf = new byte[32 * 1024];
            try (InputStream in = conn.getInputStream();
                 FileOutputStream fos = new FileOutputStream(part, append)) {
                int n;
                long lastNotifyMs = 0L;
                while ((n = in.read(buf)) != -1) {
                    if (cancelled != null && cancelled.get()) {
                        throw new IOException("Cancelled");
                    }
                    fos.write(buf, 0, n);
                    downloaded += n;
                    long now = System.currentTimeMillis();
                    if (listener != null && now - lastNotifyMs >= 200L) {
                        lastNotifyMs = now;
                        listener.onProgress(downloaded, totalBytes);
                    }
                }
                fos.flush();
            }

            if (listener != null) {
                listener.onProgress(downloaded, totalBytes);
            }
            if (dest.exists()) {
                dest.delete();
            }
            if (!part.renameTo(dest)) {
                throw new IOException("Failed to finalize virtio-win.iso");
            }
            return dest;
        } finally {
            conn.disconnect();
        }
    }
}
