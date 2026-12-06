// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Computes average FPS and 1% low FPS from measured frametime samples (ms).
 */
public final class DxvkFrametimeStats {

    public static final class Result {
        public final int sampleCount;
        public final double averageFps;
        public final double onePercentLowFps;
        public final double averageFrametimeMs;
        public final double p99FrametimeMs;

        public Result(int sampleCount, double averageFps, double onePercentLowFps, double averageFrametimeMs, double p99FrametimeMs) {
            this.sampleCount = sampleCount;
            this.averageFps = averageFps;
            this.onePercentLowFps = onePercentLowFps;
            this.averageFrametimeMs = averageFrametimeMs;
            this.p99FrametimeMs = p99FrametimeMs;
        }
    }

    private DxvkFrametimeStats() {}

    public static Result fromFrametimesMs(List<Double> frametimesMs) {
        if (frametimesMs == null || frametimesMs.isEmpty()) {
            return new Result(0, 0.0, 0.0, 0.0, 0.0);
        }

        List<Double> valid = new ArrayList<>(frametimesMs.size());
        double totalMs = 0.0;
        for (Double ft : frametimesMs) {
            if (ft != null && ft > 0.0 && Double.isFinite(ft)) {
                valid.add(ft);
                totalMs += ft;
            }
        }
        if (valid.isEmpty()) {
            return new Result(0, 0.0, 0.0, 0.0, 0.0);
        }

        double avgFrametime = totalMs / valid.size();
        double avgFps = 1000.0 / avgFrametime;

        List<Double> sortedDesc = new ArrayList<>(valid);
        sortedDesc.sort(Collections.reverseOrder());

        int slowCount = Math.max(1, (int) Math.ceil(sortedDesc.size() * 0.01));
        double slowSum = 0.0;
        for (int i = 0; i < slowCount; i++) {
            slowSum += sortedDesc.get(i);
        }
        double slowAvgMs = slowSum / slowCount;
        double onePercentLowFps = 1000.0 / slowAvgMs;
        double p99Ms = sortedDesc.get(Math.min(slowCount - 1, sortedDesc.size() - 1));

        return new Result(valid.size(), avgFps, onePercentLowFps, avgFrametime, p99Ms);
    }
}
