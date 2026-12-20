package com.dbbench;

import com.dbbench.adapter.AdapterFactory;
import com.dbbench.adapter.DbAdapter;
import com.dbbench.adapter.Schema;
import com.dbbench.config.BenchProperties;
import com.dbbench.config.KeyOrder;
import com.dbbench.config.ReplicationAck;
import com.dbbench.data.DataGenerator;
import com.dbbench.engine.DockerProbe;
import com.dbbench.engine.LoadDriver;
import com.dbbench.engine.LoadDriver.Outcome;
import com.dbbench.engine.ScaleStats;
import com.dbbench.report.ResultWriter;
import com.dbbench.workload.IngestWorkload;
import com.dbbench.workload.PointReadWorkload;
import com.dbbench.workload.ReplicaLagWorkload;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

/**
 * Runs the configured workload against one database (or cluster) for every combination of
 * replication ack x batch size x thread count. Combinations a database cannot provide are skipped with a reason.
 *
 * <p>Workloads: ingest (sequential keys, the default), replica-lag, and ingest-scale (the LSM vs B-tree experiment:
 * additionally loops over key orders and records disk write amplification and first-vs-last-decile throughput).
 */
@Component
public class BenchmarkRunner implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(BenchmarkRunner.class);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final Duration WARMUP_CAP = Duration.ofSeconds(30);
    private static final int ROW_OVERHEAD_BYTES = 64;
    private static final int MIN_TREND_SECONDS = 10;
    private static final int LOAD_THREADS = 8;
    private static final int LOAD_BATCH = 100;
    private static final int MAX_LOAD_ATTEMPTS = 3;
    private static final Duration PROBE_INTERVAL = Duration.ofMillis(10);

    private final BenchProperties p;

    public BenchmarkRunner(BenchProperties p) {
        this.p = p;
    }

    @Override
    public void run(String... args) throws Exception {
        String workload = p.workload().toLowerCase();
        if (!List.of("ingest", "replica-lag", "ingest-scale", "point-read").contains(workload)) {
            throw new IllegalArgumentException("Unknown bench.workload: " + p.workload()
                    + " (supported: ingest, replica-lag, ingest-scale, point-read)");
        }
        boolean scale = workload.equals("ingest-scale");
        boolean pointRead = workload.equals("point-read");
        if (!scale && !pointRead && !p.orders().equals(List.of(KeyOrder.SEQUENTIAL))) {
            throw new IllegalArgumentException(
                    "bench.key-orders other than [sequential] need bench.workload=ingest-scale or point-read");
        }
        if (scale && p.records() > DataGenerator.ID_SPACE) {
            throw new IllegalArgumentException("records exceed the 10-digit id space");
        }
        var writer = new ResultWriter(Path.of(p.resultsDir()));
        List<Map<String, Object>> rows = new ArrayList<>();

        try (DbAdapter db = AdapterFactory.create(p)) {
            String version = openWithRetry(db);
            log.info("== {} {} | workload={} records={} durability={} acks={} indexes={} payload={}B threads={} batches={}",
                    p.db(), version, workload, p.records(), p.durability(), p.acks(), p.secondaryIndexes(),
                    p.payloadBytes(), p.threads(), p.batchSizes());

            if (workload.equals("replica-lag") && !hasReadableReplica(db)) {
                return;
            }
            for (KeyOrder order : p.orders()) {
                var gen = new DataGenerator(p.seed(), p.users(), p.payloadBytes(), order);
                db.bind(gen);
                for (ReplicationAck ack : p.acks()) {
                    var schema = new Schema(p.secondaryIndexes(), p.durability(), ack);
                    if (!prepareOrSkip(db, schema, ack)) {
                        continue;
                    }
                    if (pointRead) {
                        for (var row : pointReads(db, version, schema, gen, writer)) {
                            row.put("notes", db.notes(schema));
                            writer.appendSummary(workload, row);
                            rows.add(row);
                        }
                        continue;
                    }
                    boolean idleLagDone = false;
                    for (int batch : p.batchSizes()) {
                        for (int threads : p.threads()) {
                            if (workload.equals("replica-lag") && threads == 0) {
                                if (idleLagDone) {
                                    continue; // no background load: batch size is irrelevant, run it once
                                }
                                idleLagDone = true;
                            }
                            db.prepare(schema);
                            var row = workload.equals("replica-lag")
                                    ? replicaLag(db, version, schema, gen, writer, batch, threads)
                                    : ingest(db, version, schema, gen, writer, batch, threads, scale);
                            row.put("notes", db.notes(schema));
                            writer.appendSummary(workload, row);
                            rows.add(row);
                        }
                    }
                }
            }
        }
        printTable(workload, rows);
        log.info("Results appended to {}", writer.summaryFile(workload).toAbsolutePath());
    }

    /**
     * Point reads: load records once (sequential-ingest at batch 100), let background work settle, warm up with a short
     * read pass, then measure each thread level on the same data. Reads are uniform over all records and verified.
     */
    private List<Map<String, Object>> pointReads(DbAdapter db, String version, Schema schema, DataGenerator gen,
                                                 ResultWriter writer) throws Exception {
        String order = gen.keyOrder().name().toLowerCase();
        String base = "%s-pointread-%s-%s".formatted(p.db(), order, ack(schema));
        db.prepare(schema);

        log.info(">> {} loading {} records", base, p.records());
        // Some databases shed load under 8 concurrent writers at 2 GB (Cassandra write timeouts, ClickHouse memory limit).
        // Reads are only meaningful on complete data, so wipe and retry with half the threads rather than abort or read on.
        Outcome load = null;
        int loadThreads = LOAD_THREADS;
        long t0 = System.nanoTime();
        for (int attempt = 1; ; attempt++) {
            t0 = System.nanoTime();
            load = LoadDriver.run(base + "-load", db, loadThreads, IngestWorkload.workers(gen, p.records(), LOAD_BATCH),
                    Duration.ofSeconds(p.maxSeconds()), p.maxErrors(), null);
            if (load.units() == p.records() && load.errors() == 0) {
                break;
            }
            String why = "%d of %d records, %d errors (%s)".formatted(load.units(), p.records(), load.errors(), load.firstError());
            if (attempt == MAX_LOAD_ATTEMPTS || loadThreads == 1) {
                throw new IllegalStateException("load incomplete after " + attempt + " attempts, last with " + loadThreads
                        + " threads: " + why + "; reads would hit missing data");
            }
            loadThreads = Math.max(1, loadThreads / 2);
            log.warn("!! load incomplete: {}; wiping and retrying with {} threads", why, loadThreads);
            db.prepare(schema);
        }
        double loadRate = load.unitsPerSecond();
        log.info("   loaded in {}s with {} threads ({} rec/s); settling {}s", fmt((System.nanoTime() - t0) / 1e9), loadThreads,
                Math.round(loadRate), p.settleSeconds());
        Thread.sleep(p.settleSeconds() * 1000L);

        int firstThreads = p.threads().get(0);
        Duration warm = Duration.ofSeconds(Math.max(5, p.readSeconds() / 3));
        LoadDriver.run(base + "-warmup", db, firstThreads, PointReadWorkload.workers(gen, p.records(), p.seed() + 1), warm,
                p.maxErrors(), null);

        List<Map<String, Object>> out = new ArrayList<>();
        for (int threads : p.threads()) {
            String label = "%s-t%d".formatted(base, threads);
            String runId = label + "-" + LocalDateTime.now().format(STAMP);
            log.info(">> {}", runId);
            Outcome o;
            long peakMem;
            var stats = new ScaleStats();
            try (var ts = writer.timeseries(runId);
                 var mem = p.dockerStats() ? new DockerProbe.PeakMemorySampler(db.container()) : null) {
                LoadDriver.IntervalSink sink = (sec, ops, units, h) -> {
                    ts.accept(sec, ops, units, h);
                    stats.accept(sec, ops, units, h);
                };
                o = LoadDriver.run(label, db, threads, PointReadWorkload.workers(gen, p.records(), p.seed() + 2 + threads),
                        Duration.ofSeconds(p.readSeconds()), p.maxErrors(), sink);
                peakMem = mem == null ? -1 : mem.peakBytes();
            }
            var t = stats.trend();
            var row = baseRow(runId, db, version, schema, threads, 1);
            row.put("key_order", order);
            row.put("records_loaded", load.units());
            row.put("load_records_per_s", Math.round(loadRate));
            row.put("load_threads", loadThreads);
            row.put("reads_done", o.units());
            row.put("errors", o.errors());
            row.put("duration_s", fmt(o.elapsedSeconds()));
            row.put("reads_per_s", Math.round(o.unitsPerSecond()));
            row.put("p50_ms", fmt(o.percentileMs(50)));
            row.put("p95_ms", fmt(o.percentileMs(95)));
            row.put("p99_ms", fmt(o.percentileMs(99)));
            row.put("p999_ms", fmt(o.percentileMs(99.9)));
            row.put("max_ms", fmt(o.maxMs()));
            boolean trendMeaningful = t.seconds() >= MIN_TREND_SECONDS;
            row.put("rate_first_10pct", trendMeaningful ? t.firstRate() : "n/a");
            row.put("rate_last_10pct", trendMeaningful ? t.lastRate() : "n/a");
            row.put("peak_container_mem_mb", mb(peakMem));
            row.put("data_dir_mb", mb(dataDirBytes(db)));
            row.put("footprint", footprint(db));
            row.put("first_error", o.firstError() == null ? "" : o.firstError());
            log.info("<< {} {} reads/s  p50={}ms p99={}ms max={}ms  errors={}  peakMemMB={}", runId, row.get("reads_per_s"),
                    row.get("p50_ms"), row.get("p99_ms"), row.get("max_ms"), o.errors(), row.get("peak_container_mem_mb"));
            out.add(row);
        }
        return out;
    }

    private boolean hasReadableReplica(DbAdapter db) {
        try (var s = db.newReplicaSession()) {
            return true;
        } catch (UnsupportedOperationException e) {
            log.warn("-- skipping replica-lag for {}: {}", p.db(), e.getMessage());
            return false;
        } catch (Exception e) {
            throw new IllegalStateException("cannot open replica session for " + p.db(), e);
        }
    }

    /** prepare() throws UnsupportedOperationException for combinations the DB can't honestly provide. */
    private boolean prepareOrSkip(DbAdapter db, Schema schema, ReplicationAck ack) throws Exception {
        try {
            db.prepare(schema);
            return true;
        } catch (UnsupportedOperationException e) {
            log.warn("-- skipping {} ack={} durability={}: {}", p.db(), ack, schema.durability(), e.getMessage());
            return false;
        }
    }

    private Map<String, Object> ingest(DbAdapter db, String version, Schema schema, DataGenerator gen, ResultWriter writer,
                                       int batch, int threads, boolean scale) throws Exception {
        String order = gen.keyOrder().name().toLowerCase();
        String label = scale
                ? "%s-scale-%s-%s-b%d-t%d".formatted(p.db(), order, ack(schema), batch, threads)
                : "%s-ingest-%s-b%d-t%d".formatted(p.db(), ack(schema), batch, threads);
        String runId = label + "-" + LocalDateTime.now().format(STAMP);

        if (p.warmupRecords() > 0) {
            LoadDriver.run(label + "-warmup", db, threads, IngestWorkload.workers(gen, p.warmupRecords(), batch),
                    WARMUP_CAP, p.maxErrors(), null);
            db.prepare(schema); // wipe warmup data; JIT and driver stay warm
        }

        log.info(">> {}", runId);
        Outcome o;
        long peakMem;
        var stats = new ScaleStats();
        long writtenBefore = blockWrites(db);
        try (var ts = writer.timeseries(runId);
             var mem = p.dockerStats() ? new DockerProbe.PeakMemorySampler(db.container()) : null) {
            LoadDriver.IntervalSink sink = (sec, ops, units, h) -> {
                ts.accept(sec, ops, units, h);
                stats.accept(sec, ops, units, h);
            };
            o = LoadDriver.run(label, db, threads, IngestWorkload.workers(gen, p.records(), batch),
                    Duration.ofSeconds(p.maxSeconds()), p.maxErrors(), sink);
            peakMem = mem == null ? -1 : mem.peakBytes();
        }
        long writtenAfter = blockWrites(db);

        long stored;
        try {
            stored = db.count();
        } catch (Exception e) { // a failed verification must not discard a finished run
            log.warn("!! {} could not verify the stored count: {}", runId, e.toString());
            stored = -1;
        }
        var row = baseRow(runId, db, version, schema, threads, batch);
        row.put("records_target", p.records());
        row.put("records_done", o.units());
        row.put("records_stored", stored);
        row.put("errors", o.errors());
        row.put("timed_out", o.timedOut());
        row.put("duration_s", fmt(o.elapsedSeconds()));
        row.put("records_per_s", Math.round(o.unitsPerSecond()));
        row.put("ops_per_s", Math.round(o.opsPerSecond()));
        row.put("p50_ms", fmt(o.percentileMs(50)));
        row.put("p95_ms", fmt(o.percentileMs(95)));
        row.put("p99_ms", fmt(o.percentileMs(99)));
        row.put("p999_ms", fmt(o.percentileMs(99.9)));
        row.put("max_ms", fmt(o.maxMs()));
        row.put("peak_container_mem_mb", mb(peakMem));
        row.put("data_dir_mb", mb(dataDirBytes(db)));
        row.put("footprint", footprint(db));
        row.put("first_error", o.firstError() == null ? "" : o.firstError());
        if (scale) {
            addScaleColumns(row, db, gen, o, stats, writtenBefore, writtenAfter);
        }

        if (stored >= 0 && stored != o.units()) {
            log.warn("!! {} acknowledged {} records but {} are stored", runId, o.units(), stored);
        }
        log.info("<< {} {} rec/s  p50={}ms p99={}ms max={}ms  stored={}  peakMemMB={}  dataDirMB={}", runId,
                row.get("records_per_s"), row.get("p50_ms"), row.get("p99_ms"), row.get("max_ms"), stored,
                row.get("peak_container_mem_mb"), row.get("data_dir_mb"));
        return row;
    }

    /**
     * Columns specific to the LSM vs B-tree experiment.
     * write_amp = bytes the container wrote to disk / bytes ingested, divided by node count so a 3-node cluster
     * is comparable with a single node. Ingested bytes are approximated as payload + {@value #ROW_OVERHEAD_BYTES} B
     * of key and fixed columns; the same approximation applies to every database, so ratios between databases hold.
     * "settled" re-reads the counter after bench.settle-seconds to include background flush/compaction/checkpoint work.
     */
    private void addScaleColumns(Map<String, Object> row, DbAdapter db, DataGenerator gen, Outcome o, ScaleStats stats,
                                 long writtenBefore, long writtenAfter) throws InterruptedException {
        var t = stats.trend();
        long settled = -1;
        if (writtenAfter >= 0 && p.settleSeconds() > 0) {
            Thread.sleep(p.settleSeconds() * 1000L);
            long after = blockWrites(db);
            settled = after < 0 ? -1 : after - writtenBefore;
        }
        long written = writtenAfter < 0 || writtenBefore < 0 ? -1 : writtenAfter - writtenBefore;
        double ingested = (double) o.units() * (p.payloadBytes() + ROW_OVERHEAD_BYTES);
        int nodes = p.endpoint(p.db().toLowerCase()).nodeCount();
        row.put("key_order", gen.keyOrder().name().toLowerCase());
        row.put("disk_written_mb", mb(written));
        row.put("disk_written_settled_mb", mb(settled));
        row.put("write_amp", amp(written, ingested, nodes));
        row.put("write_amp_settled", amp(settled, ingested, nodes));
        boolean trendMeaningful = t.seconds() >= MIN_TREND_SECONDS; // a 3-second run has 1-second "deciles": just noise
        row.put("rate_first_10pct", trendMeaningful ? t.firstRate() : "n/a");
        row.put("rate_last_10pct", trendMeaningful ? t.lastRate() : "n/a");
        row.put("rate_ratio", trendMeaningful ? fmt(t.ratio()) : "n/a");
        row.put("seconds", t.seconds());
    }

    private static String amp(long writtenBytes, double ingestedBytes, int nodes) {
        return writtenBytes < 0 || ingestedBytes == 0 ? "n/a" : String.format("%.2f", writtenBytes / ingestedBytes / nodes);
    }

    private long blockWrites(DbAdapter db) {
        return p.dockerStats() ? DockerProbe.blockWriteBytes(db.container()).orElse(-1) : -1;
    }

    /**
     * Background writers (threads x batch) load the primary while a probe measures how long an acknowledged write
     * takes to become readable on a replica. threads=0 measures lag on an idle cluster.
     */
    private Map<String, Object> replicaLag(DbAdapter db, String version, Schema schema, DataGenerator gen,
                                           ResultWriter writer, int batch, int threads) throws Exception {
        String label = "%s-lag-%s-b%d-t%d".formatted(p.db(), ack(schema), batch, threads);
        String runId = label + "-" + LocalDateTime.now().format(STAMP);
        Duration duration = Duration.ofSeconds(p.maxSeconds());
        log.info(">> {}", runId);

        CompletableFuture<Outcome> background = threads == 0
                ? CompletableFuture.completedFuture(null)
                : CompletableFuture.supplyAsync(() -> {
                    try (var ts = writer.timeseries(runId)) {
                        return LoadDriver.run(label, db, threads, IngestWorkload.workers(gen, p.records(), batch),
                                duration, p.maxErrors(), ts);
                    } catch (Exception e) {
                        throw new CompletionException(e);
                    }
                });
        ReplicaLagWorkload.Result r = ReplicaLagWorkload.probe(db, gen, duration, PROBE_INTERVAL,
                threads == 0 ? () -> false : background::isDone);
        Outcome o = background.join();

        var row = baseRow(runId, db, version, schema, threads, batch);
        row.put("background_records_per_s", o == null ? 0 : Math.round(o.unitsPerSecond()));
        row.put("background_errors", o == null ? 0 : o.errors());
        row.put("probes", r.probes());
        row.put("never_seen", r.neverSeen());
        row.put("probe_ack_p50_ms", fmt(r.ackMs(50)));
        row.put("probe_ack_p99_ms", fmt(r.ackMs(99)));
        row.put("lag_p50_ms", fmt(r.lagMs(50)));
        row.put("lag_p99_ms", fmt(r.lagMs(99)));
        row.put("lag_p999_ms", fmt(r.lagMs(99.9)));
        row.put("lag_max_ms", fmt(r.maxLagMs()));
        log.info("<< {} probes={} ack p50={}ms | lag p50={}ms p99={}ms max={}ms | background {} rec/s", runId,
                r.probes(), row.get("probe_ack_p50_ms"), row.get("lag_p50_ms"), row.get("lag_p99_ms"),
                row.get("lag_max_ms"), row.get("background_records_per_s"));
        return row;
    }

    private LinkedHashMap<String, Object> baseRow(String runId, DbAdapter db, String version, Schema schema,
                                                  int threads, int batch) {
        var row = new LinkedHashMap<String, Object>();
        row.put("run_id", runId);
        row.put("db", p.db());
        row.put("db_version", version);
        row.put("workload", p.workload());
        row.put("durability", schema.durability());
        row.put("replication_ack", schema.ack());
        row.put("nodes", p.endpoint(p.db().toLowerCase()).nodeCount());
        row.put("secondary_indexes", schema.secondaryIndexes());
        row.put("payload_bytes", p.payloadBytes());
        row.put("threads", threads);
        row.put("batch_size", batch);
        return row;
    }

    private long dataDirBytes(DbAdapter db) {
        return p.dockerStats() && db.dataDir() != null && !db.dataDir().isBlank()
                ? DockerProbe.dataDirBytes(db.container(), db.dataDir()).orElse(-1) : -1;
    }

    private static String footprint(DbAdapter db) throws Exception {
        return db.footprint().entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(";"));
    }

    private static String ack(Schema schema) {
        return schema.ack().name().toLowerCase();
    }

    /** Containers report "healthy" slightly before some DBs accept clients (e.g. DynamoDB Local, Memcached have no healthcheck). */
    private static String openWithRetry(DbAdapter db) throws Exception {
        long deadline = System.currentTimeMillis() + 90_000;
        while (true) {
            try {
                db.open();
                return db.version();
            } catch (Exception e) {
                if (System.currentTimeMillis() > deadline) {
                    throw e;
                }
                log.info("waiting for {} to accept connections ({})", db.name(), e.getMessage());
                db.close();
                Thread.sleep(2000);
            }
        }
    }

    private static void printTable(String workload, List<Map<String, Object>> rows) {
        var sb = new StringBuilder("\n");
        if (workload.startsWith("ingest")) {
            String fmt = "%-15s %-7s %6s %7s %10s %9s %9s %10s %10s %9s %9s %6s%n";
            sb.append(String.format(fmt, "db", "ack", "batch", "threads", "rec/s", "p50 ms", "p99 ms", "max ms", "stored",
                    "mem MB", "disk MB", "errs"));
            for (var r : rows) {
                sb.append(String.format(fmt, r.get("db"), r.get("replication_ack"), r.get("batch_size"), r.get("threads"),
                        r.get("records_per_s"), r.get("p50_ms"), r.get("p99_ms"), r.get("max_ms"), r.get("records_stored"),
                        r.get("peak_container_mem_mb"), r.get("data_dir_mb"), r.get("errors")));
            }
        } else if (workload.equals("point-read")) {
            String fmt = "%-15s %-7s %7s %10s %9s %9s %9s %10s %9s %6s%n";
            sb.append(String.format(fmt, "db", "ack", "threads", "reads/s", "p50 ms", "p99 ms", "p99.9 ms", "max ms", "mem MB", "errs"));
            for (var r : rows) {
                sb.append(String.format(fmt, r.get("db"), r.get("replication_ack"), r.get("threads"), r.get("reads_per_s"),
                        r.get("p50_ms"), r.get("p99_ms"), r.get("p999_ms"), r.get("max_ms"), r.get("peak_container_mem_mb"),
                        r.get("errors")));
            }
        } else {
            String fmt = "%-15s %-7s %6s %7s %12s %8s %10s %10s %10s %10s%n";
            sb.append(String.format(fmt, "db", "ack", "batch", "threads", "bg rec/s", "probes", "ack p50", "lag p50",
                    "lag p99", "lag max"));
            for (var r : rows) {
                sb.append(String.format(fmt, r.get("db"), r.get("replication_ack"), r.get("batch_size"), r.get("threads"),
                        r.get("background_records_per_s"), r.get("probes"), r.get("probe_ack_p50_ms"), r.get("lag_p50_ms"),
                        r.get("lag_p99_ms"), r.get("lag_max_ms")));
            }
        }
        log.info(sb.toString());
    }

    private static String fmt(double v) {
        return String.format("%.2f", v);
    }

    private static String mb(long bytes) {
        return bytes < 0 ? "n/a" : String.format("%.1f", bytes / 1024.0 / 1024.0);
    }
}
