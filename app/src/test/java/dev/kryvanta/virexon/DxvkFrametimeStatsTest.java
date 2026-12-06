// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class DxvkFrametimeStatsTest {

    @Test
    public void returnsZerosForEmptyOrInvalidSamples() {
        DxvkFrametimeStats.Result empty = DxvkFrametimeStats.fromFrametimesMs(Collections.emptyList());
        assertEquals(0, empty.sampleCount);
        assertEquals(0.0, empty.averageFps, 0.001);

        DxvkFrametimeStats.Result invalid = DxvkFrametimeStats.fromFrametimesMs(Arrays.asList(-5.0, 0.0, Double.NaN, null));
        assertEquals(0, invalid.sampleCount);
    }

    @Test
    public void computesUniformSixtyFpsCorrectly() {
        List<Double> frames = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            frames.add(1000.0 / 60.0);
        }
        DxvkFrametimeStats.Result result = DxvkFrametimeStats.fromFrametimesMs(frames);
        assertEquals(120, result.sampleCount);
        assertEquals(60.0, result.averageFps, 0.01);
        assertEquals(60.0, result.onePercentLowFps, 0.01);
    }

    @Test
    public void computesOnePercentLowFromSlowestPercent() {
        List<Double> frames = new ArrayList<>();
        for (int i = 0; i < 99; i++) {
            frames.add(10.0); // 100 FPS baseline
        }
        frames.add(50.0); // single 20 FPS hitch in 100 frames (top 1%)

        DxvkFrametimeStats.Result result = DxvkFrametimeStats.fromFrametimesMs(frames);
        assertEquals(100, result.sampleCount);
        assertEquals(1000.0 / 10.4, result.averageFps, 0.05);
        assertEquals(20.0, result.onePercentLowFps, 0.05);
        assertEquals(50.0, result.p99FrametimeMs, 0.01);
    }
}
