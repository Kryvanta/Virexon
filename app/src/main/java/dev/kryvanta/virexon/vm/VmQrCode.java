// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import android.graphics.Bitmap;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Pure-Java ISO/IEC 18004 Byte-mode QR Code generator (EC Level L, versions 1..6, up to 134 bytes).
 */
public final class VmQrCode {
    public static final class Matrix {
        public final int size;
        public final boolean[] modules;

        Matrix(int size, boolean[] modules) {
            this.size = size;
            this.modules = modules;
        }

        public boolean get(int x, int y) {
            return modules[y * size + x];
        }
    }

    private static final class Spec {
        final int size;
        final int dataCodewords;
        final int ecPerBlock;
        final int blocks;
        final int[] alignCoords;

        Spec(int size, int dataCodewords, int ecPerBlock, int blocks, int[] alignCoords) {
            this.size = size;
            this.dataCodewords = dataCodewords;
            this.ecPerBlock = ecPerBlock;
            this.blocks = blocks;
            this.alignCoords = alignCoords;
        }

        int maxBytes() {
            return (dataCodewords * 8 - 12) / 8;
        }
    }

    private static final Spec[] SPECS = {
        new Spec(21, 19, 7, 1, new int[0]),
        new Spec(25, 34, 10, 1, new int[] {6, 18}),
        new Spec(29, 55, 15, 1, new int[] {6, 22}),
        new Spec(33, 80, 20, 1, new int[] {6, 26}),
        new Spec(37, 108, 26, 1, new int[] {6, 30}),
        new Spec(41, 136, 18, 2, new int[] {6, 34}),
    };

    private static final int[] GF_EXP = new int[512];
    private static final int[] GF_LOG = new int[256];

    static {
        int x = 1;
        for (int i = 0; i < 255; i++) {
            GF_EXP[i] = x;
            GF_LOG[x] = i;
            x <<= 1;
            if ((x & 0x100) != 0) x ^= 0x11d;
        }
        for (int i = 255; i < 512; i++) {
            GF_EXP[i] = GF_EXP[i - 255];
        }
    }

    private VmQrCode() {}

    public static Matrix encode(String text) {
        if (text == null || text.isEmpty()) return null;
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        Spec spec = null;
        for (Spec s : SPECS) {
            if (bytes.length <= s.maxBytes()) {
                spec = s;
                break;
            }
        }
        if (spec == null) return null;

        byte[] data = encodeDataCodewords(bytes, spec);
        byte[] codewords = interleaveWithEcc(data, spec);

        int n = spec.size;
        boolean[] fixed = new boolean[n * n];
        boolean[] base = new boolean[n * n];
        placeFunctionPatterns(spec, base, fixed);
        placeDataBits(codewords, n, base, fixed);

        int bestPenalty = Integer.MAX_VALUE;
        boolean[] bestGrid = new boolean[0];
        for (int mask = 0; mask < 8; mask++) {
            boolean[] grid = applyMaskAndFormat(base, fixed, n, mask);
            int p = penalty(grid, n);
            if (p < bestPenalty) {
                bestPenalty = p;
                bestGrid = grid;
            }
        }
        return new Matrix(n, bestGrid);
    }

    public static Bitmap renderBitmap(String text, int targetPx) {
        Matrix matrix = encode(text);
        if (matrix == null || targetPx <= 0) return null;
        int quiet = 2;
        int totalModules = matrix.size + quiet * 2;
        int cell = Math.max(1, targetPx / totalModules);
        int imgSize = totalModules * cell;
        int[] pixels = new int[imgSize * imgSize];
        Arrays.fill(pixels, 0xFFFFFFFF);
        for (int y = 0; y < matrix.size; y++) {
            for (int x = 0; x < matrix.size; x++) {
                if (!matrix.get(x, y)) continue;
                int py0 = (y + quiet) * cell;
                int px0 = (x + quiet) * cell;
                for (int dy = 0; dy < cell; dy++) {
                    int row = (py0 + dy) * imgSize + px0;
                    Arrays.fill(pixels, row, row + cell, 0xFF000000);
                }
            }
        }
        return Bitmap.createBitmap(pixels, imgSize, imgSize, Bitmap.Config.ARGB_8888);
    }

    private static byte[] encodeDataCodewords(byte[] bytes, Spec spec) {
        boolean[] bits = new boolean[spec.dataCodewords * 8];
        int bitCount = 0;
        // Mode 0100 (Byte), 8-bit character count (versions 1..9)
        bitCount = pushBits(bits, bitCount, 0b0100, 4);
        bitCount = pushBits(bits, bitCount, bytes.length, 8);
        for (byte b : bytes) {
            bitCount = pushBits(bits, bitCount, b & 0xFF, 8);
        }
        int term = Math.min(4, bits.length - bitCount);
        bitCount += term;
        while ((bitCount % 8) != 0) bitCount++;

        byte[] out = new byte[spec.dataCodewords];
        int byteLen = bitCount / 8;
        for (int i = 0; i < byteLen; i++) {
            int v = 0;
            for (int b = 0; b < 8; b++) {
                if (bits[i * 8 + b]) v |= (1 << (7 - b));
            }
            out[i] = (byte) v;
        }
        int pad = 0xEC;
        for (int i = byteLen; i < spec.dataCodewords; i++) {
            out[i] = (byte) pad;
            pad = (pad == 0xEC) ? 0x11 : 0xEC;
        }
        return out;
    }

    private static int pushBits(boolean[] bits, int pos, int value, int count) {
        for (int i = count - 1; i >= 0; i--) {
            bits[pos++] = ((value >>> i) & 1) != 0;
        }
        return pos;
    }

    private static int[] rsGenerator(int ecCount) {
        int[] poly = {1};
        for (int i = 0; i < ecCount; i++) {
            int[] factor = {1, GF_EXP[i]};
            int[] next = new int[poly.length + 1];
            for (int a = 0; a < poly.length; a++) {
                for (int b = 0; b < factor.length; b++) {
                    int pa = poly[a];
                    int fb = factor[b];
                    if (pa != 0 && fb != 0) {
                        next[a + b] ^= GF_EXP[GF_LOG[pa] + GF_LOG[fb]];
                    }
                }
            }
            poly = next;
        }
        return poly;
    }

    private static byte[] rsRemainder(byte[] data, int ecCount) {
        int[] gen = rsGenerator(ecCount);
        int[] res = new int[ecCount];
        for (byte b : data) {
            int factor = (b & 0xFF) ^ res[0];
            System.arraycopy(res, 1, res, 0, ecCount - 1);
            res[ecCount - 1] = 0;
            if (factor != 0) {
                int logF = GF_LOG[factor];
                for (int j = 0; j < ecCount; j++) {
                    int g = gen[j + 1];
                    if (g != 0) res[j] ^= GF_EXP[logF + GF_LOG[g]];
                }
            }
        }
        byte[] out = new byte[ecCount];
        for (int i = 0; i < ecCount; i++) out[i] = (byte) res[i];
        return out;
    }

    private static byte[] interleaveWithEcc(byte[] data, Spec spec) {
        int blockDataLen = spec.dataCodewords / spec.blocks;
        byte[][] dataBlocks = new byte[spec.blocks][];
        byte[][] ecBlocks = new byte[spec.blocks][];
        for (int b = 0; b < spec.blocks; b++) {
            dataBlocks[b] = Arrays.copyOfRange(data, b * blockDataLen, (b + 1) * blockDataLen);
            ecBlocks[b] = rsRemainder(dataBlocks[b], spec.ecPerBlock);
        }
        byte[] out = new byte[spec.dataCodewords + spec.blocks * spec.ecPerBlock];
        int k = 0;
        for (int i = 0; i < blockDataLen; i++) {
            for (int b = 0; b < spec.blocks; b++) out[k++] = dataBlocks[b][i];
        }
        for (int i = 0; i < spec.ecPerBlock; i++) {
            for (int b = 0; b < spec.blocks; b++) out[k++] = ecBlocks[b][i];
        }
        return out;
    }

    private static void setFixed(boolean[] grid, boolean[] fixed, int n, int x, int y, boolean dark) {
        if (x >= 0 && x < n && y >= 0 && y < n) {
            grid[y * n + x] = dark;
            fixed[y * n + x] = true;
        }
    }

    private static void placeFunctionPatterns(Spec spec, boolean[] grid, boolean[] fixed) {
        int n = spec.size;
        int[][] finders = {{3, 3}, {n - 4, 3}, {3, n - 4}};
        for (int[] f : finders) {
            int cx = f[0], cy = f[1];
            for (int dy = -4; dy <= 4; dy++) {
                for (int dx = -4; dx <= 4; dx++) {
                    int dist = Math.max(Math.abs(dx), Math.abs(dy));
                    boolean dark = dist != 2 && dist != 4;
                    setFixed(grid, fixed, n, cx + dx, cy + dy, dark);
                }
            }
        }
        for (int i = 8; i < n - 8; i++) {
            boolean dark = (i % 2) == 0;
            setFixed(grid, fixed, n, i, 6, dark);
            setFixed(grid, fixed, n, 6, i, dark);
        }
        for (int cy : spec.alignCoords) {
            for (int cx : spec.alignCoords) {
                boolean overlapsFinder = (cx == 6 && cy == 6)
                        || (cx == 6 && cy == n - 7)
                        || (cx == n - 7 && cy == 6);
                if (overlapsFinder) continue;
                for (int dy = -2; dy <= 2; dy++) {
                    for (int dx = -2; dx <= 2; dx++) {
                        int dist = Math.max(Math.abs(dx), Math.abs(dy));
                        setFixed(grid, fixed, n, cx + dx, cy + dy, dist != 1);
                    }
                }
            }
        }
        setFixed(grid, fixed, n, 8, n - 8, true);
        for (int i = 0; i <= 8; i++) {
            if (i != 6) {
                setFixed(grid, fixed, n, 8, i, false);
                setFixed(grid, fixed, n, i, 8, false);
            }
        }
        for (int i = n - 8; i < n; i++) {
            setFixed(grid, fixed, n, i, 8, false);
            if (i > n - 8) setFixed(grid, fixed, n, 8, i, false);
        }
    }

    private static void placeDataBits(byte[] codewords, int n, boolean[] grid, boolean[] fixed) {
        int bitIdx = 0;
        int totalBits = codewords.length * 8;
        int right = n - 1;
        boolean upward = true;
        while (right >= 1) {
            if (right == 6) right--;
            for (int step = 0; step < n; step++) {
                int y = upward ? (n - 1 - step) : step;
                for (int dx = 0; dx <= 1; dx++) {
                    int x = right - dx;
                    if (fixed[y * n + x]) continue;
                    boolean dark = false;
                    if (bitIdx < totalBits) {
                        int b = codewords[bitIdx >>> 3] & 0xFF;
                        dark = ((b >>> (7 - (bitIdx & 7))) & 1) != 0;
                    }
                    grid[y * n + x] = dark;
                    bitIdx++;
                }
            }
            right -= 2;
            upward = !upward;
        }
    }

    private static boolean[] applyMaskAndFormat(boolean[] base, boolean[] fixed, int n, int mask) {
        boolean[] grid = Arrays.copyOf(base, base.length);
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                if (fixed[y * n + x]) continue;
                boolean invert;
                switch (mask) {
                    case 0: invert = (x + y) % 2 == 0; break;
                    case 1: invert = y % 2 == 0; break;
                    case 2: invert = x % 3 == 0; break;
                    case 3: invert = (x + y) % 3 == 0; break;
                    case 4: invert = ((y / 2) + (x / 3)) % 2 == 0; break;
                    case 5: invert = (x * y) % 2 + (x * y) % 3 == 0; break;
                    case 6: invert = ((x * y) % 2 + (x * y) % 3) % 2 == 0; break;
                    default: invert = ((x + y) % 2 + (x * y) % 3) % 2 == 0; break;
                }
                if (invert) grid[y * n + x] = !grid[y * n + x];
            }
        }
        int fmt = formatBits(mask);
        for (int i = 0; i <= 5; i++) setFmt(grid, n, 8, i, fmt, i);
        setFmt(grid, n, 8, 7, fmt, 6);
        setFmt(grid, n, 8, 8, fmt, 7);
        setFmt(grid, n, 7, 8, fmt, 8);
        for (int i = 0; i <= 5; i++) setFmt(grid, n, 5 - i, 8, fmt, 9 + i);

        for (int i = 0; i <= 7; i++) setFmt(grid, n, n - 1 - i, 8, fmt, i);
        for (int i = 0; i <= 6; i++) setFmt(grid, n, 8, n - 7 + i, fmt, 8 + i);
        return grid;
    }

    private static void setFmt(boolean[] grid, int n, int x, int y, int fmt, int bitPos) {
        grid[y * n + x] = ((fmt >>> bitPos) & 1) != 0;
    }

    private static int formatBits(int mask) {
        int data = (0b01 << 3) | mask;
        int rem = data << 10;
        int poly = 0x537;
        for (int i = 14; i >= 10; i--) {
            if (((rem >>> i) & 1) != 0) rem ^= (poly << (i - 10));
        }
        return ((data << 10) | rem) ^ 0x5412;
    }

    private static int penalty(boolean[] grid, int n) {
        int score = 0;
        for (int r = 0; r < n; r++) {
            int runLen = 1;
            boolean prev = grid[r * n];
            for (int c = 1; c < n; c++) {
                boolean cur = grid[r * n + c];
                if (cur == prev) {
                    runLen++;
                } else {
                    if (runLen >= 5) score += 3 + (runLen - 5);
                    prev = cur;
                    runLen = 1;
                }
            }
            if (runLen >= 5) score += 3 + (runLen - 5);
        }
        for (int c = 0; c < n; c++) {
            int runLen = 1;
            boolean prev = grid[c];
            for (int r = 1; r < n; r++) {
                boolean cur = grid[r * n + c];
                if (cur == prev) {
                    runLen++;
                } else {
                    if (runLen >= 5) score += 3 + (runLen - 5);
                    prev = cur;
                    runLen = 1;
                }
            }
            if (runLen >= 5) score += 3 + (runLen - 5);
        }
        for (int r = 0; r < n - 1; r++) {
            for (int c = 0; c < n - 1; c++) {
                boolean v = grid[r * n + c];
                if (v == grid[r * n + c + 1]
                        && v == grid[(r + 1) * n + c]
                        && v == grid[(r + 1) * n + c + 1]) {
                    score += 3;
                }
            }
        }
        int dark = 0;
        for (boolean m : grid) if (m) dark++;
        int pct = dark * 100 / grid.length;
        int k = Math.abs(pct - 50) / 5;
        return score + k * 10;
    }
}
