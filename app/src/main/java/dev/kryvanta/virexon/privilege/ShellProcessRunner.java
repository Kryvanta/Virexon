// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.privilege;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Bounded-timeout subprocess runner draining stdout/stderr on daemon threads.
 */
public final class ShellProcessRunner {

    public static final String SU_PATH_PREFIX =
            "PATH=/product/bin:/apex/com.android.runtime/bin:/system/bin:/system/xbin:/sbin:/debug_ramdisk:$PATH";
    private static final long MIN_TIMEOUT_MS = 500L;
    private static final long MAX_TIMEOUT_MS = 180_000L;
    private static final long STREAM_JOIN_MS = 500L;

    public static final class Result {
        public final int exitCode;
        public final String stdout;
        public final String stderr;

        public Result(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout;
            this.stderr = stderr;
        }
    }

    private ShellProcessRunner() {
    }

    public static String shellSingleQuote(String value) {
        String safe = value == null ? "" : value;
        return "'" + safe.replace("'", "'\\''") + "'";
    }

    public static String wrapSuCommand(String command) {
        return SU_PATH_PREFIX + " exec su -c " + shellSingleQuote(command);
    }

    public static Result runSu(String command, long timeoutMs, String threadPrefix) {
        return run(
                java.util.Arrays.asList("/system/bin/sh", "-c", wrapSuCommand(command)),
                null,
                timeoutMs,
                threadPrefix,
                false
        );
    }

    public static Result run(
            List<String> command,
            Map<String, String> extraEnv,
            long timeoutMs,
            String threadPrefix,
            boolean redirectErrorStream
    ) {
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            if (extraEnv != null && !extraEnv.isEmpty()) {
                pb.environment().putAll(extraEnv);
            }
            pb.redirectErrorStream(redirectErrorStream);
            process = pb.start();
            try {
                process.getOutputStream().close();
            } catch (IOException ignored) {
            }

            final Process procRef = process;
            final String[] stdout = {""};
            final String[] stderr = {""};
            Thread outThread = new Thread(
                    () -> stdout[0] = readAll(procRef.getInputStream()),
                    threadPrefix + "-out"
            );
            outThread.setDaemon(true);
            outThread.start();

            Thread errThread = null;
            if (!redirectErrorStream) {
                errThread = new Thread(
                        () -> stderr[0] = readAll(procRef.getErrorStream()),
                        threadPrefix + "-err"
                );
                errThread.setDaemon(true);
                errThread.start();
            }

            long effectiveTimeout = Math.max(MIN_TIMEOUT_MS, Math.min(MAX_TIMEOUT_MS, timeoutMs));
            if (process.waitFor(effectiveTimeout, TimeUnit.MILLISECONDS)) {
                outThread.join(STREAM_JOIN_MS);
                if (errThread != null) {
                    errThread.join(STREAM_JOIN_MS);
                }
                return new Result(process.exitValue(), stdout[0].trim(), stderr[0].trim());
            } else {
                process.destroyForcibly();
                outThread.join(STREAM_JOIN_MS);
                if (errThread != null) {
                    errThread.join(STREAM_JOIN_MS);
                }
                return new Result(-1, stdout[0].trim(), "Timed out after " + effectiveTimeout + " ms");
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            if (process != null) {
                process.destroyForcibly();
            }
            return new Result(-2, "", "Interrupted");
        } catch (Throwable t) {
            String msg = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
            return new Result(-2, "", msg);
        }
    }

    private static String readAll(InputStream in) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            return bos.toString(StandardCharsets.UTF_8.name());
        } catch (IOException ignored) {
            return "";
        }
    }
}
