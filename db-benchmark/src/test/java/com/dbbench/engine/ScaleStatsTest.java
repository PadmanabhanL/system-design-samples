package com.dbbench.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class ScaleStatsTest {

    @Test
    void comparesFirstAndLastTenthOfSeconds() {
        // 20 seconds: first two at 1000/s, last two at 250/s
        var series = new java.util.ArrayList<Long>();
        series.add(1000L);
        series.add(1000L);
        for (int i = 0; i < 16; i++) {
            series.add(500L);
        }
        series.add(250L);
        series.add(250L);
        var t = ScaleStats.trend(series);
        assertEquals(1000, t.firstRate());
        assertEquals(250, t.lastRate());
        assertEquals(0.25, t.ratio(), 1e-9);
        assertEquals(20, t.seconds());
    }

    @Test
    void dropsTheDrainedPartialSecondAtTheEnd() {
        var stats = new ScaleStats();
        for (int s = 1; s <= 4; s++) {
            stats.accept(s, 0, 100, null);
        }
        stats.accept(5, 0, 3, null); // partial drain
        var t = stats.trend();
        assertEquals(4, t.seconds());
        assertEquals(100, t.lastRate());
    }

    @Test
    void tooFewSamplesGivesNoTrend() {
        assertEquals(0, ScaleStats.trend(List.of(5L)).ratio());
        assertEquals(0, new ScaleStats().trend().seconds());
    }
}
