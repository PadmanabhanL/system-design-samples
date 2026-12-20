package com.dbbench.engine;

import com.dbbench.adapter.DbAdapter;
import com.dbbench.adapter.Session;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.HdrHistogram.Histogram;
import org.HdrHistogram.Recorder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs a closed-loop workload: N threads, each with its own session, each doing op after op as fast as the DB answers.
 * Only the database call is timed; preparing the op (e.g. generating records) happens outside the timed region.
 * Latency goes into an HdrHistogram; a 1-second sampler emits a time series so stalls (checkpoints,
 * compactions, snapshots) are visible instead of being averaged away.
 */
public final class LoadDriver {

    private static final Logger log = LoggerFactory.getLogger(LoadDriver.class);
    private static final int CONSOLE_EVERY_SECONDS = 5;

    /** One timed database operation; returns how many units (e.g. records) it processed. */
    @FunctionalInterface
    public interface Op {
        long run(Session s) throws Exception;
    }

    /** Hands out the next op for one thread, or null when the workload is finished. */
    @FunctionalInterface
    public interface Worker {
        Op next();
    }

    @FunctionalInterface
    public interface IntervalSink {
        void accept(long second, long ops, long units, Histogram interval);
    }

    public record Outcome(long ops, long units, long errors, long elapsedNanos, Histogram latency,
                          boolean timedOut, String firstError) {

        public double elapsedSeconds() {
            return elapsedNanos / 1e9;
        }

        public double unitsPerSecond() {
            return elapsedNanos == 0 ? 0 : units / elapsedSeconds();
        }

        public double opsPerSecond() {
            return elapsedNanos == 0 ? 0 : ops / elapsedSeconds();
        }

        public double percentileMs(double p) {
            return latency.getTotalCount() == 0 ? 0 : latency.getValueAtPercentile(p) / 1e6;
        }

        public double maxMs() {
            return latency.getMaxValue() / 1e6;
        }
    }

    private LoadDriver() {}

    public static Outcome run(String label, DbAdapter adapter, int threads, Supplier<Worker> workers,
                              Duration maxDuration, long maxErrors, IntervalSink sink) throws Exception {
        var recorder = new Recorder(3);
        var total = new Histogram(3);
        var ops = new AtomicLong();
        var units = new AtomicLong();
        var errors = new AtomicLong();
        var stop = new AtomicBoolean();
        var timedOut = new AtomicBoolean();
        var firstError = new AtomicReference<String>();

        long start = System.nanoTime();
        long deadline = start + maxDuration.toNanos();

        ScheduledExecutorService sampler = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().daemon().name(label + "-sampler").factory());
        var lastOps = new long[1];
        var lastUnits = new long[1];
        var second = new long[1];
        Runnable sample = () -> {
            Histogram interval = recorder.getIntervalHistogram();
            total.add(interval);
            long o = ops.get();
            long u = units.get();
            second[0]++;
            if (sink != null) {
                sink.accept(second[0], o - lastOps[0], u - lastUnits[0], interval);
            }
            if (second[0] % CONSOLE_EVERY_SECONDS == 0) {
                log.info("[{}] {}s  units/s={}  p99={}ms  done={}  errors={}", label, second[0], u - lastUnits[0],
                        fmt(interval.getTotalCount() == 0 ? 0 : interval.getValueAtPercentile(99) / 1e6), u, errors.get());
            }
            lastOps[0] = o;
            lastUnits[0] = u;
        };
        sampler.scheduleAtFixedRate(sample, 1, 1, TimeUnit.SECONDS);

        ExecutorService pool = Executors.newFixedThreadPool(threads, Thread.ofPlatform().name(label + "-w", 0).factory());
        List<Future<?>> futures = new ArrayList<>(threads);
        for (int t = 0; t < threads; t++) {
            futures.add(pool.submit(() -> {
                Worker worker = workers.get();
                try (Session session = adapter.newSession()) {
                    while (!stop.get()) {
                        Op op = worker.next();
                        if (op == null) {
                            break;
                        }
                        long t0 = System.nanoTime();
                        try {
                            long u = op.run(session);
                            long t1 = System.nanoTime();
                            recorder.recordValue(t1 - t0);
                            ops.incrementAndGet();
                            units.addAndGet(u);
                            if (t1 > deadline) {
                                timedOut.set(true);
                                stop.set(true);
                            }
                        } catch (Exception e) {
                            long n = errors.incrementAndGet();
                            if (firstError.compareAndSet(null, rootMessage(e))) {
                                log.warn("[{}] first error: {}", label, firstError.get());
                            }
                            if (n >= maxErrors) {
                                log.error("[{}] aborting after {} errors", label, n);
                                stop.set(true);
                            }
                        }
                    }
                }
                return null;
            }));
        }

        pool.shutdown();
        Exception workerFailure = null;
        for (Future<?> f : futures) {
            try {
                f.get();
            } catch (ExecutionException e) {
                workerFailure = e; // e.g. could not open a session
            }
        }
        long elapsed = System.nanoTime() - start;

        sampler.shutdown();
        sampler.awaitTermination(5, TimeUnit.SECONDS);
        sample.run(); // drain the last partial second

        if (workerFailure != null && ops.get() == 0) {
            throw workerFailure;
        }
        return new Outcome(ops.get(), units.get(), errors.get(), elapsed, total, timedOut.get(), firstError.get());
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t.getClass().getSimpleName() + ": " + t.getMessage();
    }

    static String fmt(double v) {
        return String.format("%.2f", v);
    }
}
