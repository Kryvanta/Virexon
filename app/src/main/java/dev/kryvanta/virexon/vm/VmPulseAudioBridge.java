// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import android.content.Context;
import android.system.Os;

import com.winlator.cmod.core.TarCompressorUtils;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Starts an isolated PulseAudio daemon backed by module-aaudio-sink over a Unix socket for QEMU intel-hda.
 */
public final class VmPulseAudioBridge {

    private static final Logger LOG = Logger.getLogger(VmPulseAudioBridge.class.getName());

    private static final String[] PULSE_LIBS = {
            "libltdl.so",
            "libpulseaudio.so",
            "libpulse.so",
            "libpulsecommon-13.0.so",
            "libpulsecore-13.0.so",
            "libsndfile.so"
    };

    private static final int MAX_LOG_BYTES = 64 * 1024;
    private static final int PCM_FRAME_BYTES = 4;

    public interface PcmConsumer {
        void onPcm(byte[] data, int length);
    }

    private final Context context;
    private final File vmDir;
    private final File paDir;
    private final File socketFile;
    private final File logFile;
    private volatile Process process;
    private Thread logDrainThread;
    private volatile boolean muted = false;
    private volatile String lastError = "";
    private volatile int monitorTcpPort = -1;
    private volatile boolean tapRunning = false;
    private volatile Socket tapSocket;
    private Thread tapThread;

    public VmPulseAudioBridge(Context context, File vmDir) {
        this.context = context.getApplicationContext();
        this.vmDir = vmDir;
        this.paDir = new File(this.context.getFilesDir(), "pulseaudio");
        this.socketFile = new File(vmDir, "pa.sock");
        this.logFile = new File(vmDir, "pa.log");
    }

    public String getSocketPath() {
        return socketFile.getAbsolutePath();
    }

    public File getLogFile() {
        return logFile;
    }

    public String getLastError() {
        return lastError;
    }

    public int getMonitorTcpPort() {
        return monitorTcpPort;
    }

    public boolean isMuted() {
        return muted;
    }

    public synchronized void setMuted(boolean mute) {
        this.muted = mute;
        if (mute) {
            stop();
        } else {
            start();
        }
    }

    public boolean isRunning() {
        return process != null && process.isAlive() && socketFile.exists();
    }

    public synchronized boolean start() {
        if (muted) {
            return false;
        }
        stop();
        lastError = "";
        try {
            preparePulseAudioRuntime();
            File daemonBin = new File(paDir, "libpulseaudio.so");
            if (!daemonBin.isFile()) {
                recordLog("[PulseAudio] Missing daemon binary: " + daemonBin.getAbsolutePath());
                lastError = "Missing libpulseaudio.so";
                return false;
            }
            if (!vmDir.exists()) {
                vmDir.mkdirs();
            }
            if (socketFile.exists()) {
                socketFile.delete();
            }

            File tmpDir = new File(vmDir, "tmp");
            if (!tmpDir.exists()) {
                tmpDir.mkdirs();
            }

            monitorTcpPort = pickFreeLoopbackPort();
            File cfgFile = new File(vmDir, "vm-default.pa");
            String cfg = "load-module module-native-protocol-unix auth-anonymous=1 auth-cookie-enabled=0 socket=\""
                    + socketFile.getAbsolutePath() + "\"\n"
                    + "load-module module-aaudio-sink\n"
                    + "set-default-sink AAudioSink\n"
                    + "load-module module-simple-protocol-tcp rate=44100 format=s16le channels=2 source=AAudioSink.monitor record=true playback=false port="
                    + monitorTcpPort + " listen=127.0.0.1\n";
            try (FileOutputStream fos = new FileOutputStream(cfgFile, false)) {
                fos.write(cfg.getBytes(StandardCharsets.UTF_8));
            }

            File modulesDir = new File(paDir, "modules/arm64");
            String ldPath = "/system/lib64:" + modulesDir.getAbsolutePath() + ":" + paDir.getAbsolutePath()
                    + ":" + context.getApplicationInfo().nativeLibraryDir;

            ProcessBuilder pb = new ProcessBuilder(
                    daemonBin.getAbsolutePath(),
                    "--system=false",
                    "--disable-shm=true",
                    "--fail=false",
                    "-n",
                    "--file=" + cfgFile.getAbsolutePath(),
                    "--daemonize=false",
                    "--use-pid-file=false",
                    "--exit-idle-time=-1"
            );
            pb.environment().put("LD_LIBRARY_PATH", ldPath);
            pb.environment().put("HOME", paDir.getAbsolutePath());
            pb.environment().put("TMPDIR", tmpDir.getAbsolutePath());
            pb.directory(paDir);
            pb.redirectErrorStream(true);
            process = pb.start();
            startLogDrainThread(process);

            long deadlineMs = System.currentTimeMillis() + 2000L;
            while (System.currentTimeMillis() < deadlineMs && process.isAlive()) {
                if (socketFile.exists()) {
                    return true;
                }
                Thread.sleep(50L);
            }
            boolean ready = socketFile.exists();
            if (!ready) {
                lastError = "PulseAudio socket not ready";
                recordLog("[PulseAudio] Timed out waiting for socket: " + socketFile.getAbsolutePath());
                stop();
            }
            return ready;
        } catch (Exception e) {
            lastError = e.getMessage() != null ? e.getMessage() : e.toString();
            recordLog("[PulseAudio] Exception: " + lastError);
            stop();
            return false;
        }
    }

    public synchronized void stop() {
        stopWebAudioTap();
        monitorTcpPort = -1;
        Process p = process;
        process = null;
        if (p != null) {
            try {
                p.destroy();
                if (!p.waitFor(600, TimeUnit.MILLISECONDS)) {
                    p.destroyForcibly();
                }
            } catch (Exception e) {
                LOG.log(Level.FINE, "Stopping PulseAudio daemon", e);
                p.destroyForcibly();
            }
        }
        Thread t = logDrainThread;
        logDrainThread = null;
        if (t != null) {
            t.interrupt();
        }
        if (socketFile.exists()) {
            socketFile.delete();
        }
    }

    public synchronized void startWebAudioTap(final PcmConsumer consumer) {
        if (!isRunning() || monitorTcpPort <= 0 || consumer == null) {
            return;
        }
        if (tapRunning && tapThread != null && tapThread.isAlive()) {
            return;
        }
        stopWebAudioTap();
        tapRunning = true;
        final int port = monitorTcpPort;
        Thread t = new Thread(() -> runTapLoop(port, consumer), "VirexonWebAudioTap");
        t.setDaemon(true);
        t.start();
        tapThread = t;
    }

    public synchronized void stopWebAudioTap() {
        tapRunning = false;
        Socket s = tapSocket;
        tapSocket = null;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
        Thread t = tapThread;
        tapThread = null;
        if (t != null) {
            t.interrupt();
        }
    }

    private void runTapLoop(int port, PcmConsumer consumer) {
        int consecutiveErrors = 0;
        while (tapRunning && isRunning()) {
            Socket socket = new Socket();
            try {
                socket.connect(new InetSocketAddress("127.0.0.1", port), 1500);
                socket.setTcpNoDelay(true);
                socket.setSoTimeout(2000);
                synchronized (this) {
                    if (!tapRunning || !isRunning()) {
                        socket.close();
                        return;
                    }
                    tapSocket = socket;
                }
                consecutiveErrors = 0;
                byte[] buf = new byte[4096];
                int carry = 0;
                InputStream in = socket.getInputStream();
                while (tapRunning && isRunning()) {
                    int n;
                    try {
                        n = in.read(buf, carry, buf.length - carry);
                    } catch (SocketTimeoutException timeout) {
                        continue;
                    }
                    if (n <= 0) break;
                    int total = carry + n;
                    int aligned = total & ~(PCM_FRAME_BYTES - 1);
                    if (aligned > 0) {
                        consumer.onPcm(buf, aligned);
                    }
                    int rem = total - aligned;
                    if (rem > 0) {
                        System.arraycopy(buf, aligned, buf, 0, rem);
                    }
                    carry = rem;
                }
            } catch (Exception e) {
                if (!tapRunning || !isRunning()) break;
                consecutiveErrors++;
                try {
                    Thread.sleep(consecutiveErrors <= 5 ? 500L : 1500L);
                } catch (InterruptedException ie) {
                    break;
                }
            } finally {
                try {
                    socket.close();
                } catch (IOException ignored) {
                }
                synchronized (this) {
                    if (tapSocket == socket) {
                        tapSocket = null;
                    }
                }
            }
        }
    }

    private static int pickFreeLoopbackPort() {
        try (ServerSocket ss = new ServerSocket()) {
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress("127.0.0.1", 0));
            return ss.getLocalPort();
        } catch (IOException e) {
            return 4715;
        }
    }

    private void startLogDrainThread(final Process target) {
        Thread t = new Thread(() -> {
            long written = 0L;
            try (FileOutputStream fos = new FileOutputStream(logFile, false);
                 BufferedReader reader = new BufferedReader(
                         new InputStreamReader(target.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (written < MAX_LOG_BYTES) {
                        byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
                        fos.write(bytes);
                        fos.flush();
                        written += bytes.length;
                    }
                }
            } catch (IOException e) {
                if (process != null) {
                    LOG.log(Level.FINE, "PulseAudio log stream closed", e);
                }
            }
        }, "VirexonPulseLog");
        t.setDaemon(true);
        t.start();
        logDrainThread = t;
    }

    private void recordLog(String message) {
        if (message == null || vmDir == null) return;
        try {
            if (!vmDir.exists()) vmDir.mkdirs();
            try (FileOutputStream fos = new FileOutputStream(logFile, false)) {
                fos.write((message + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            LOG.log(Level.WARNING, "Failed to write PulseAudio log", e);
        }
    }

    private void preparePulseAudioRuntime() throws IOException {
        if (!paDir.exists() && !paDir.mkdirs()) {
            throw new IOException("Cannot create pulseaudio dir");
        }
        File modulesDir = new File(paDir, "modules/arm64");
        if (!modulesDir.isDirectory()) {
            TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, context, "pulseaudio.tzst", paDir);
        }
        chmodSharedObjects(modulesDir);
        File nativeDir = new File(context.getApplicationInfo().nativeLibraryDir);
        for (String libName : PULSE_LIBS) {
            File src = new File(nativeDir, libName);
            File dst = new File(paDir, libName);
            if (src.isFile() && (!dst.isFile() || dst.length() != src.length())) {
                QemuRuntimeInstaller.copyFile(src, dst);
                chmodFile0755(dst);
            }
        }
    }

    private static void chmodSharedObjects(File dir) {
        if (dir == null || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isFile() && f.getName().endsWith(".so")) {
                chmodFile0755(f);
            }
        }
    }

    private static void chmodFile0755(File f) {
        try {
            Os.chmod(f.getAbsolutePath(), 0755);
        } catch (Exception e) {
            LOG.log(Level.FINE, "Os.chmod fallback for " + f.getName(), e);
            f.setExecutable(true, false);
        }
    }
}
