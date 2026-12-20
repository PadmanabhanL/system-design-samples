package com.dbbench.engine;

import java.util.ArrayList;
import java.util.List;
import org.HdrHistogram.Histogram;

/**
 * Per-second throughput of one run, used to see whether a database slows down as the data grows.
 * A B-tree whose index outgrows memory degrades steadily; an LSM tree holds a flatter line (until compaction debt hits).
 * The last sample is the drained partial second after the run ends, so it is dropped.
 */
public final class ScaleStats implements LoadDriver.IntervalSink {

    /** Mean rates of the first and last tenth of the seconds, and their ratio (last / first; 1.0 = no slowdown). */
    public record Trend(long firstRate, long lastRate, double ratio, int seconds) {}

    private final List<Long> unitsPerSecond = new ArrayList<>();

    @Override
    public synchronized void accept(long second, long ops, long units, Histogram interval) {
        unitsPerSecond.add(units);
    }

    public synchronized Trend trend() {
        List<Long> full = unitsPerSecond.isEmpty() ? List.of() : unitsPerSecond.subList(0, unitsPerSecond.size() - 1);
        return trend(full);
    }

    static Trend trend(List<Long> perSecond) {
        int n = perSecond.size();
        if (n < 2) {
            return new Trend(0, 0, 0, n);
        }
        int window = Math.max(1, n / 10);
        double first = mean(perSecond.subList(0, window));
        double last = mean(perSecond.subList(n - window, n));
        return new Trend(Math.round(first), Math.round(last), first == 0 ? 0 : last / first, n);
    }

    private static double mean(List<Long> xs) {
        return xs.stream().mapToLong(Long::longValue).average().orElse(0);
    }
}
