// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import android.content.Context;
import android.system.Os;

import com.winlator.cmod.core.TarCompressorUtils;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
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

    private final Context context;
    private final File vmDir;
    private final File paDir;
    private final File socketFile;
    private final File logFile;
    private volatile Process process;
    private Thread logDrainThread;
    private volatile boolean muted = false;
    private volatile String lastError = "";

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

            File cfgFile = new File(vmDir, "vm-default.pa");
            String cfg = "load-module module-native-protocol-unix auth-anonymous=1 auth-cookie-enabled=0 socket=\""
                    + socketFile.getAbsolutePath() + "\"\n"
                    + "load-module module-aaudio-sink\n"
                    + "set-default-sink AAudioSink\n";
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
