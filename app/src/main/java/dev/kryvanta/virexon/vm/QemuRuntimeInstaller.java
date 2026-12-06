// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import android.content.Context;
import android.system.Os;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.tukaani.xz.XZInputStream;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;

/**
 * Extracts QEMU AArch64 runtime binaries, shared libraries, and EDK2 UEFI firmware into filesDir/qemu.
 */
public final class QemuRuntimeInstaller {

    public static final String ASSET_NAME = "qemu-aarch64-runtime.txz";
    public static final String RUNTIME_VERSION = "11.1.4-v3";
    public static final long PFLASH_BANK_SIZE_BYTES = 64L * 1024L * 1024L;

    public interface ProgressCallback {
        void onProgress(String message);
    }

    private QemuRuntimeInstaller() {}

    public static File getQemuRootDir(Context context) {
        return new File(context.getFilesDir(), "qemu");
    }

    public static File getQemuBinary(Context context) {
        return new File(getQemuRootDir(context), "bin/qemu-system-aarch64");
    }

    public static File getQemuImgBinary(Context context) {
        return new File(getQemuRootDir(context), "bin/qemu-img");
    }

    public static File getLibDir(Context context) {
        return new File(getQemuRootDir(context), "lib");
    }

    public static File getShareQemuDir(Context context) {
        return new File(getQemuRootDir(context), "share/qemu");
    }

    public static File getEdk2CodeFile(Context context) {
        return new File(getShareQemuDir(context), "edk2-aarch64-code.fd");
    }

    public static File getEdk2VarsTemplate(Context context) {
        return new File(getShareQemuDir(context), "edk2-arm-vars.fd");
    }

    private static boolean isReadableRegularOrLinkedFile(File file) {
        return file != null && file.isFile() && Files.isReadable(file.toPath());
    }

    public static boolean isInstalled(Context context) {
        File root = getQemuRootDir(context);
        File marker = new File(root, ".virexon_qemu_version");
        File libDir = getLibDir(context);
        if (!marker.isFile()
                || !getQemuBinary(context).isFile()
                || !getQemuImgBinary(context).isFile()
                || !getEdk2CodeFile(context).isFile()
                || !isReadableRegularOrLinkedFile(new File(libDir, "libzstd.so.1"))
                || !isReadableRegularOrLinkedFile(new File(libDir, "libz.so.1"))
                || !isReadableRegularOrLinkedFile(new File(libDir, "libglib-2.0.so.0"))) {
            return false;
        }
        try {
            String ver = new String(Files.readAllBytes(marker.toPath()), StandardCharsets.UTF_8).trim();
            return RUNTIME_VERSION.equals(ver);
        } catch (IOException e) {
            return false;
        }
    }

    public static synchronized void reinstall(Context context, ProgressCallback callback) throws IOException {
        deleteTreeNoFollow(getQemuRootDir(context));
        installIfNeeded(context, callback);
    }

    public static synchronized void installIfNeeded(Context context, ProgressCallback callback) throws IOException {
        if (isInstalled(context)) {
            return;
        }
        File root = getQemuRootDir(context);
        if (root.exists() || Files.isSymbolicLink(root.toPath())) {
            deleteTreeNoFollow(root);
        }
        if (!root.mkdirs()) {
            throw new IOException("Cannot create QEMU directory: " + root.getAbsolutePath());
        }

        if (callback != null) {
            callback.onProgress("Extracting QEMU AArch64 runtime...");
        }

        Path rootPath = root.toPath().toAbsolutePath().normalize();
        String canonicalRootPath = root.getCanonicalPath();
        String canonicalRoot = canonicalRootPath + File.separator;
        byte[] buffer = new byte[32 * 1024];

        try (InputStream assetIn = new BufferedInputStream(context.getAssets().open(ASSET_NAME));
             XZInputStream xzIn = new XZInputStream(assetIn);
             TarArchiveInputStream tarIn = new TarArchiveInputStream(xzIn)) {
            TarArchiveEntry entry;
            while ((entry = tarIn.getNextTarEntry()) != null) {
                String rel = normalizeEntryName(entry.getName());
                if (rel.isEmpty()) {
                    continue;
                }
                Path outPath = rootPath.resolve(rel).normalize();
                if (!outPath.startsWith(rootPath) || outPath.equals(rootPath)) {
                    throw new IOException("Blocked tar entry outside target root: " + rel);
                }
                ensureSafeAncestors(rootPath, canonicalRootPath, outPath);
                File outFile = outPath.toFile();
                String canonicalOut = outFile.getCanonicalPath();
                if (!canonicalOut.equals(canonicalRootPath) && !canonicalOut.startsWith(canonicalRoot)) {
                    throw new IOException("Blocked tar entry outside target root: " + rel);
                }

                if (entry.isDirectory()) {
                    if (!Files.isSymbolicLink(outPath) && !outFile.exists() && !outFile.mkdirs()) {
                        throw new IOException("Failed to create dir: " + outFile);
                    }
                    continue;
                }

                File parent = outFile.getParentFile();
                if (parent != null && !parent.exists() && !parent.mkdirs()) {
                    throw new IOException("Failed to create parent dir: " + parent);
                }

                if (entry.isSymbolicLink()) {
                    String linkTarget = entry.getLinkName();
                    if (linkTarget == null || linkTarget.isEmpty() || linkTarget.startsWith("/")) {
                        throw new IOException("Blocked unsafe symlink target: " + linkTarget);
                    }
                    Path parentPath = outPath.getParent() != null ? outPath.getParent() : rootPath;
                    Path resolvedTarget = parentPath.resolve(linkTarget).normalize();
                    if (!resolvedTarget.startsWith(rootPath)) {
                        throw new IOException("Blocked escaping symlink target: " + linkTarget);
                    }
                    if (outFile.exists() || Files.isSymbolicLink(outPath)) {
                        outFile.delete();
                    }
                    try {
                        Os.symlink(linkTarget, outFile.getAbsolutePath());
                    } catch (Exception e) {
                        throw new IOException("Failed to create symlink " + outFile + " to " + linkTarget, e);
                    }
                    continue;
                }

                try (BufferedOutputStream out = new BufferedOutputStream(new FileOutputStream(outFile))) {
                    int n;
                    while ((n = tarIn.read(buffer)) != -1) {
                        out.write(buffer, 0, n);
                    }
                }

                if (rel.startsWith("bin/") || rel.startsWith("lib/") || (entry.getMode() & 0111) != 0) {
                    try {
                        Os.chmod(outFile.getAbsolutePath(), 0755);
                    } catch (Exception ignored) {
                        outFile.setExecutable(true, false);
                    }
                }
            }
        }

        if (callback != null) {
            callback.onProgress("Preparing EDK2 AArch64 UEFI firmware...");
        }
        ensurePflashBank64MiB(getEdk2CodeFile(context));
        File varsTemplate = getEdk2VarsTemplate(context);
        if (varsTemplate.isFile()) {
            ensurePflashBank64MiB(varsTemplate);
        } else {
            createBlankPflash64MiB(varsTemplate);
        }

        File marker = new File(root, ".virexon_qemu_version");
        try (FileOutputStream out = new FileOutputStream(marker)) {
            out.write(RUNTIME_VERSION.getBytes(StandardCharsets.UTF_8));
        }
    }

    public static void ensurePflashBank64MiB(File file) throws IOException {
        if (file == null || !file.isFile()) {
            throw new IOException("Missing UEFI firmware file: " + file);
        }
        long current = file.length();
        if (current >= PFLASH_BANK_SIZE_BYTES) {
            return;
        }
        byte[] zeros = new byte[64 * 1024];
        try (FileOutputStream out = new FileOutputStream(file, true)) {
            long remaining = PFLASH_BANK_SIZE_BYTES - current;
            while (remaining > 0) {
                int chunk = (int) Math.min(zeros.length, remaining);
                out.write(zeros, 0, chunk);
                remaining -= chunk;
            }
        }
    }

    public static void createBlankPflash64MiB(File file) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        try (FileOutputStream out = new FileOutputStream(file, false)) {
            byte[] zeros = new byte[64 * 1024];
            long remaining = PFLASH_BANK_SIZE_BYTES;
            while (remaining > 0) {
                int chunk = (int) Math.min(zeros.length, remaining);
                out.write(zeros, 0, chunk);
                remaining -= chunk;
            }
        }
    }

    public static void copyFile(File src, File dst) throws IOException {
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        byte[] buf = new byte[64 * 1024];
        try (InputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst)) {
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
        }
    }

    private static String normalizeEntryName(String raw) {
        String s = raw == null ? "" : raw;
        while (s.startsWith("./")) {
            s = s.substring(2);
        }
        while (s.startsWith("/")) {
            s = s.substring(1);
        }
        return s;
    }

    private static void ensureSafeAncestors(Path rootPath, String canonicalRootPath, Path outPath)
            throws IOException {
        Path rel = rootPath.relativize(outPath);
        Path current = rootPath;
        int count = rel.getNameCount();
        for (int i = 0; i < count - 1; i++) {
            current = current.resolve(rel.getName(i));
            if (Files.isSymbolicLink(current)) {
                Path target = Files.readSymbolicLink(current);
                if (target.isAbsolute()) {
                    throw new IOException("Blocked extraction through absolute symlink ancestor: " + current);
                }
                String realCur = current.toFile().getCanonicalPath();
                if (!realCur.equals(canonicalRootPath) && !realCur.startsWith(canonicalRootPath + File.separator)) {
                    throw new IOException("Blocked extraction through escaping symlink ancestor: " + current);
                }
            }
        }
    }

    public static void deleteTreeNoFollow(File root) {
        if (root == null) return;
        Path rootPath = root.toPath();
        if (!Files.exists(rootPath, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(rootPath)) {
            return;
        }
        try {
            Files.walkFileTree(rootPath, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.deleteIfExists(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                    Files.deleteIfExists(dir);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) throws IOException {
                    Files.deleteIfExists(file);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
        }
    }
}
