// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Measures and clears Mesa/Turnip/DXVK/VKD3D shader caches without touching save data or configs.
 */
public final class ShaderCacheManager {

    private static final Set<String> CACHE_DIR_NAMES = new HashSet<>(Arrays.asList(
            "mesa_shader_cache",
            "mesa_shader_cache_sf",
            "radv_builtin_shaders",
            "nv_cache",
            "dxvk-cache"
    ));

    private static final String[] CACHE_FILE_SUFFIXES = new String[]{
            ".dxvk-cache",
            "vkd3d-proton.cache",
            "vkd3d-proton.cache.write"
    };

    public static final class ClearResult {
        public final int filesDeleted;
        public final long bytesFreed;

        public ClearResult(int filesDeleted, long bytesFreed) {
            this.filesDeleted = filesDeleted;
            this.bytesFreed = bytesFreed;
        }
    }

    private ShaderCacheManager() {}

    public static List<File> defaultRoots(File homePath, File tmpDir, File rootTmpDir) {
        return Arrays.asList(homePath, tmpDir, rootTmpDir);
    }

    public static long measureCacheBytes(List<File> roots) {
        if (roots == null) return 0L;
        long total = 0L;
        for (File root : roots) {
            if (root != null && root.exists()) {
                total += scan(root, false, null);
            }
        }
        return total;
    }

    public static ClearResult clearShaderCaches(List<File> roots) {
        if (roots == null) return new ClearResult(0, 0L);
        int[] deleted = new int[]{0};
        long freed = 0L;
        for (File root : roots) {
            if (root != null && root.exists()) {
                freed += scan(root, true, deleted);
            }
        }
        return new ClearResult(deleted[0], freed);
    }

    private static long scan(File node, boolean deleteMatches, int[] deletedCount) {
        if (node == null || !node.exists() || Files.isSymbolicLink(node.toPath())) return 0L;
        String name = node.getName();
        if (node.isDirectory()) {
            if (CACHE_DIR_NAMES.contains(name)) {
                return measureOrDeleteTree(node, deleteMatches, deletedCount);
            }
            long sum = 0L;
            File[] children = node.listFiles();
            if (children != null) {
                for (File child : children) {
                    sum += scan(child, deleteMatches, deletedCount);
                }
            }
            return sum;
        }
        if (isCacheFile(name)) {
            long len = node.length();
            if (deleteMatches && node.delete()) {
                if (deletedCount != null) deletedCount[0]++;
                return len;
            }
            return deleteMatches ? 0L : len;
        }
        return 0L;
    }

    private static long measureOrDeleteTree(File node, boolean deleteMatches, int[] deletedCount) {
        if (node == null || Files.isSymbolicLink(node.toPath())) return 0L;
        long bytes = 0L;
        if (node.isDirectory()) {
            File[] children = node.listFiles();
            if (children != null) {
                for (File child : children) {
                    bytes += measureOrDeleteTree(child, deleteMatches, deletedCount);
                }
            }
            if (deleteMatches) {
                node.delete();
            }
            return bytes;
        }
        bytes = node.length();
        if (deleteMatches) {
            if (node.delete() && deletedCount != null) {
                deletedCount[0]++;
            }
        }
        return bytes;
    }

    private static boolean isCacheFile(String name) {
        if (name == null) return false;
        for (String suffix : CACHE_FILE_SUFFIXES) {
            if (name.endsWith(suffix) || name.equals(suffix)) {
                return true;
            }
        }
        return false;
    }
}
