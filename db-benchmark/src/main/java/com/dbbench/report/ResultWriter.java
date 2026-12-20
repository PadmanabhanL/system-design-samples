package com.dbbench.report;

import com.dbbench.engine.LoadDriver;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.stream.Collectors;
import org.HdrHistogram.Histogram;

/**
 * results/summary-<workload>.csv one row per run, appended across invocations (all DBs end up in one file)
 * results/timeseries/<run>.csv   one row per second of a run
 */
public final class ResultWriter {

    private final Path dir;

    public ResultWriter(Path dir) throws IOException {
        this.dir = dir;
        Files.createDirectories(dir.resolve("timeseries"));
    }

    public Path summaryFile(String workload) {
        return dir.resolve("summary-" + workload + ".csv");
    }

    public synchronized void appendSummary(String workload, Map<String, ?> row) throws IOException {
        Path file = summaryFile(workload);
        boolean fresh = Files.notExists(file);
        try (BufferedWriter w = Files.newBufferedWriter(file, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
            if (fresh) {
                w.write(String.join(",", row.keySet()));
                w.newLine();
            }
            w.write(row.values().stream().map(v -> csv(String.valueOf(v))).collect(Collectors.joining(",")));
            w.newLine();
        }
    }

    public TimeSeries timeseries(String runId) throws IOException {
        return new TimeSeries(dir.resolve("timeseries").resolve(runId + ".csv"));
    }

    static String csv(String v) {
        return v.contains(",") || v.contains("\"") ? "\"" + v.replace("\"", "\"\"") + "\"" : v;
    }

    public static final class TimeSeries implements LoadDriver.IntervalSink, AutoCloseable {
        private final BufferedWriter w;

        TimeSeries(Path file) throws IOException {
            w = Files.newBufferedWriter(file);
            w.write("second,ops,units,p50_ms,p99_ms,max_ms");
            w.newLine();
        }

        @Override
        public synchronized void accept(long second, long ops, long units, Histogram h) {
            boolean empty = h.getTotalCount() == 0;
            try {
                w.write(String.format("%d,%d,%d,%.3f,%.3f,%.3f", second, ops, units,
                        empty ? 0 : h.getValueAtPercentile(50) / 1e6,
                        empty ? 0 : h.getValueAtPercentile(99) / 1e6,
                        empty ? 0 : h.getMaxValue() / 1e6));
                w.newLine();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        @Override
        public void close() throws IOException {
            w.close();
        }
    }
}
