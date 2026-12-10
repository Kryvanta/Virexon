// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import dev.kryvanta.virexon.VirexonHardwareProbe;
import dev.kryvanta.virexon.privilege.ShellProcessRunner;
import dev.kryvanta.virexon.privilege.VirexonPrivilegeManager;

/**
 * Starts and cleanly stops qemu-system-aarch64 under Root (KVM / Boost TCG) or Non-Root mode.
 */
public final class QemuProcessRunner {

    public interface Listener {
        void onLogLine(String line);
        void onExited(int exitCode);
    }

    private final Context context;
    private final WindowsVmConfig config;
    private final VirexonVirtualizationProbe.AccelMode accelMode;
    private final File vmDir;
    private final File pidFile;
    private final File logFile;
    private final AtomicBoolean stopping = new AtomicBoolean(false);
    private volatile String audioSocketPath;
    private final int qmpPort;
    private Process process;
    private Thread logThread;

    public QemuProcessRunner(
            Context context,
            WindowsVmConfig config,
            VirexonVirtualizationProbe.AccelMode accelMode,
            File vmDir
    ) {
        this.context = context.getApplicationContext();
        this.config = config;
        this.accelMode = accelMode;
        this.vmDir = vmDir;
        this.pidFile = new File(vmDir, "qemu.pid");
        this.logFile = new File(vmDir, "qemu.log");
        this.qmpPort = Math.max(1024, config.vncPort) + 1000;
    }

    public int getQmpPort() {
        return qmpPort;
    }

    public void setAudioSocketPath(String audioSocketPath) {
        this.audioSocketPath = audioSocketPath;
    }

    public File getLogFile() {
        return logFile;
    }

    public synchronized void start(Listener listener) throws IOException {
        if (process != null) {
            return;
        }
        stopping.set(false);
        if (pidFile.exists()) {
            pidFile.delete();
        }
        File serialLog = new File(vmDir, "serial.log");
        File tmpDir = new File(vmDir, "tmp");
        if (!tmpDir.exists()) {
            tmpDir.mkdirs();
        }

        int tbSizeMb = QemuCommandBuilder.computeRecommendedTbSizeMb(
                VirexonHardwareProbe.read(context).totalRamBytes, config.ramMb);
        List<String> qemuArgs = QemuCommandBuilder.buildArguments(
                config,
                accelMode,
                QemuRuntimeInstaller.getQemuBinary(context).getAbsolutePath(),
                QemuRuntimeInstaller.getShareQemuDir(context).getAbsolutePath(),
                QemuRuntimeInstaller.getEdk2CodeFile(context).getAbsolutePath(),
                serialLog.getAbsolutePath(),
                audioSocketPath,
                qmpPort,
                tbSizeMb
        );

        String libDir = QemuRuntimeInstaller.getLibDir(context).getAbsolutePath();
        final String bigCoreMask = accelMode.requiresRoot ? VirexonHardwareProbe.detectBigCoreHexMask() : "";
        ProcessBuilder pb;
        if (accelMode.requiresRoot) {
            VirexonPrivilegeManager.applyRootRuntimeBoost();
            String cmd = QemuCommandBuilder.buildShellCommandForRoot(
                    libDir,
                    tmpDir.getAbsolutePath(),
                    qemuArgs,
                    pidFile.getAbsolutePath(),
                    accelMode.requiresRoot,
                    bigCoreMask
            );
            pb = new ProcessBuilder("/system/bin/sh", "-c", ShellProcessRunner.wrapSuCommand(cmd));
        } else {
            pb = new ProcessBuilder(qemuArgs);
            pb.environment().put("LD_LIBRARY_PATH", libDir);
            pb.environment().put("TMPDIR", tmpDir.getAbsolutePath());
            pb.environment().put("G_SLICE", "always-malloc");
        }
        pb.directory(vmDir);
        pb.redirectErrorStream(true);

        process = pb.start();
        final Process running = process;
        logThread = new Thread(() -> {
            try (FileOutputStream logOut = new FileOutputStream(logFile, false);
                 BufferedReader reader = new BufferedReader(
                         new InputStreamReader(running.getInputStream(), StandardCharsets.UTF_8))) {
                String header = "[Virexon VM] mode=" + accelMode.displayLabel
                        + (bigCoreMask.isEmpty() ? "" : " affinity=0x" + bigCoreMask)
                        + " vnc=127.0.0.1:" + config.vncPort
                        + "\n[Virexon VM] cmd=" + String.join(" ", qemuArgs) + "\n";
                logOut.write(header.getBytes(StandardCharsets.UTF_8));
                String line;
                while ((line = reader.readLine()) != null) {
                    logOut.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                    logOut.flush();
                    if (listener != null) {
                        listener.onLogLine(line);
                    }
                }
            } catch (IOException ignored) {
                // Stream closed on process termination
            }
            int code = -1;
            try {
                code = running.waitFor();
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            synchronized (QemuProcessRunner.this) {
                if (process == running) {
                    process = null;
                }
            }
            if (listener != null && !stopping.get()) {
                listener.onExited(code);
            }
        }, "VirexonQemuLog");
        logThread.setDaemon(true);
        logThread.start();
    }

    public void stop() {
        stopping.set(true);
        Process p;
        synchronized (this) {
            p = process;
            process = null;
        }
        if (accelMode.requiresRoot) {
            killRootPidIfPresent();
        }
        if (p != null) {
            try {
                p.destroy();
                if (!p.waitFor(1200, TimeUnit.MILLISECONDS)) {
                    p.destroyForcibly();
                }
            } catch (Exception ignored) {
                p.destroyForcibly();
            }
        }
        if (pidFile.exists()) {
            pidFile.delete();
        }
    }

    private void killRootPidIfPresent() {
        if (!pidFile.isFile()) {
            return;
        }
        try {
            String pidStr = new String(Files.readAllBytes(pidFile.toPath()), StandardCharsets.UTF_8).trim();
            if (!pidStr.isEmpty() && pidStr.matches("\\d+")) {
                ShellProcessRunner.runSu(
                        "kill -TERM " + pidStr + " 2>/dev/null; sleep 0.4; kill -9 " + pidStr + " 2>/dev/null || true",
                        2000L,
                        "virexon-kill"
                );
            }
        } catch (Exception ignored) {
            // Best-effort cleanup
        }
    }

    public static String readLogTail(File logFile, int maxChars) {
        if (logFile == null || !logFile.isFile() || maxChars <= 0) return "";
        try (RandomAccessFile raf = new RandomAccessFile(logFile, "r")) {
            long len = raf.length();
            long maxBytes = Math.min(len, (long) maxChars * 4L);
            long start = Math.max(0L, len - maxBytes);
            raf.seek(start);
            byte[] bytes = new byte[(int) (len - start)];
            raf.readFully(bytes);
            String txt = new String(bytes, StandardCharsets.UTF_8);
            if (txt.length() > maxChars) {
                return txt.substring(txt.length() - maxChars);
            }
            return txt;
        } catch (IOException e) {
            return e.getMessage() != null ? e.getMessage() : "";
        }
    }
}
