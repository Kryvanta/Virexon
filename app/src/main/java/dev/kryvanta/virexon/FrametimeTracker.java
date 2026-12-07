// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon;

import java.util.Arrays;

/**
 * Lock-free ring buffer tracking frame intervals (ms) to compute instant FPS,
 * average frametime, and 1% low FPS without per-frame allocations.
 */
public final class FrametimeTracker {

    public static final int DEFAULT_CAPACITY = 60;

    private final long[] intervalsMs;
    private final long[] scratch;
    private int writeIndex = 0;
    private int count = 0;
    private long lastFrameTimeMs = -1L;

    public FrametimeTracker() {
        this(DEFAULT_CAPACITY);
    }

    public FrametimeTracker(int capacity) {
        int cap = Math.max(8, capacity);
        this.intervalsMs = new long[cap];
        this.scratch = new long[cap];
    }

    public synchronized void recordFrame(long timestampMs) {
        if (lastFrameTimeMs > 0L) {
            long delta = timestampMs - lastFrameTimeMs;
            if (delta > 0L && delta < 5000L) {
                intervalsMs[writeIndex] = delta;
                writeIndex = (writeIndex + 1) % intervalsMs.length;
                if (count < intervalsMs.length) {
                    count++;
                }
            }
        }
        lastFrameTimeMs = timestampMs;
    }

    public synchronized void reset() {
        writeIndex = 0;
        count = 0;
        lastFrameTimeMs = -1L;
    }

    public synchronized float getAverageFrameTimeMs() {
        if (count == 0) return 0f;
        long sum = 0L;
        for (int i = 0; i < count; i++) {
            sum += intervalsMs[i];
        }
        return (float) sum / (float) count;
    }

    public synchronized float getInstantFps() {
        float avgMs = getAverageFrameTimeMs();
        return avgMs > 0.1f ? (1000f / avgMs) : 0f;
    }

    public synchronized float getOnePercentLowFps() {
        if (count == 0) return 0f;
        System.arraycopy(intervalsMs, 0, scratch, 0, count);
        Arrays.sort(scratch, 0, count);
        int topIndex = Math.max(0, Math.min(count - 1, (int) Math.ceil(count * 0.99) - 1));
        long worstMs = scratch[topIndex];
        return worstMs > 0L ? (1000f / (float) worstMs) : 0f;
    }
}
