package com.dbbench.adapter.redis;

import com.dbbench.adapter.DbAdapter;
import com.dbbench.adapter.Replication;
import com.dbbench.adapter.Schema;
import com.dbbench.adapter.Session;
import com.dbbench.config.BenchProperties;
import com.dbbench.config.ReplicationAck;
import com.dbbench.model.Rec;
import io.lettuce.core.FlushMode;
import io.lettuce.core.KeyScanCursor;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisFuture;
import io.lettuce.core.ScanArgs;
import io.lettuce.core.ScanCursor;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.async.RedisAsyncCommands;
import io.lettuce.core.api.sync.RedisCommands;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Single-threaded in-memory store. A record is a hash; "secondary indexes" have to be maintained
 * by the application as extra structures, which is the point: each one is another write.
 * <ul>
 *   <li>index 1: sorted set per user, scored by ts  -> range queries by user and time</li>
 *   <li>index 2: set per category                   -> lookup by category</li>
 *   <li>index 3: one global sorted set by amount     -> range by amount</li>
 * </ul>
 * Cluster (redis-repl): one primary, two replicas, always asynchronous. Stronger acks use WAIT n, which blocks until
 * n replicas have RECEIVED the writes (in memory, not on disk) - it does not make Redis a consistent store.
 */
public final class RedisAdapter implements DbAdapter {

    private static final long COMMAND_TIMEOUT_SECONDS = 30;

    private final BenchProperties.Endpoint cfg;
    private RedisClient client;
    private StatefulRedisConnection<String, String> admin;
    private volatile int indexes;
    private volatile int waitReplicas;
    private RedisClient replicaClient;

    public RedisAdapter(BenchProperties.Endpoint cfg) {
        this.cfg = cfg;
    }

    @Override
    public String name() {
        return "redis";
    }

    @Override
    public void open() {
        client = RedisClient.create(cfg.url());
        admin = client.connect();
    }

    @Override
    public String version() {
        return parseInfo(admin.sync().info("server")).getOrDefault("redis_version", "?");
    }

    @Override
    public void prepare(Schema schema) throws InterruptedException {
        Replication.check(cfg, schema.ack());
        indexes = schema.secondaryIndexes();
        waitReplicas = switch (schema.ack()) {
            case NONE, LEADER -> 0;
            case QUORUM -> 1;                 // primary + 1 replica = 2 of 3
            case ALL -> cfg.nodeCount() - 1;  // every replica
        };
        RedisCommands<String, String> c = admin.sync();
        if (cfg.replicated()) {
            waitForReplicas(c);
        }
        c.flushall(FlushMode.SYNC); // SYNC so memory is really released before measuring
        switch (schema.durability()) {
            case SHIPPED -> { /* default: periodic RDB snapshots, AOF off */ }
            case RELAXED -> {
                c.configSet("appendonly", "yes");
                c.configSet("appendfsync", "everysec");
            }
            case STRICT -> {
                c.configSet("appendonly", "yes");
                c.configSet("appendfsync", "always");
            }
        }
        waitForPersistenceIdle(c);
    }

    private void waitForReplicas(RedisCommands<String, String> c) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 60_000;
        String connected = "0";
        while (System.currentTimeMillis() < deadline) {
            connected = parseInfo(c.info("replication")).getOrDefault("connected_slaves", "0");
            if (Integer.parseInt(connected) == cfg.nodeCount() - 1) {
                return;
            }
            Thread.sleep(200);
        }
        throw new IllegalStateException("only " + connected + " replicas connected");
    }

    /** Turning AOF on (or FLUSHALL with save points) forks a background job; don't start measuring during it. */
    private static void waitForPersistenceIdle(RedisCommands<String, String> c) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            Map<String, String> p = parseInfo(c.info("persistence"));
            if ("0".equals(p.get("aof_rewrite_in_progress"))
                    && "0".equals(p.get("aof_rewrite_scheduled"))
                    && "0".equals(p.get("rdb_bgsave_in_progress"))) {
                return;
            }
            Thread.sleep(200);
        }
    }

    @Override
    public Session newSession() {
        return new RedisSession(client.connect(), indexes, waitReplicas);
    }

    @Override
    public synchronized Session newReplicaSession() {
        if (cfg.replicaUrl() == null || cfg.replicaUrl().isBlank()) {
            throw new UnsupportedOperationException("redis: no replica-url configured");
        }
        if (replicaClient == null) {
            replicaClient = RedisClient.create(cfg.replicaUrl());
        }
        return new RedisSession(replicaClient.connect(), 0, 0);
    }

    @Override
    public long count() {
        RedisCommands<String, String> c = admin.sync();
        if (indexes == 0) {
            return c.dbsize();
        }
        long n = 0;
        ScanArgs args = ScanArgs.Builder.matches("rec:*").limit(10_000);
        KeyScanCursor<String> cursor = c.scan(ScanCursor.INITIAL, args);
        n += cursor.getKeys().size();
        while (!cursor.isFinished()) {
            cursor = c.scan(cursor, args);
            n += cursor.getKeys().size();
        }
        return n;
    }

    @Override
    public Map<String, Long> footprint() {
        Map<String, String> mem = parseInfo(admin.sync().info("memory"));
        var m = new LinkedHashMap<String, Long>();
        m.put("used_memory_bytes", Long.parseLong(mem.getOrDefault("used_memory", "0")));
        m.put("used_memory_rss_bytes", Long.parseLong(mem.getOrDefault("used_memory_rss", "0")));
        m.put("used_memory_peak_bytes", Long.parseLong(mem.getOrDefault("used_memory_peak", "0")));
        m.put("total_keys", admin.sync().dbsize());
        return m;
    }

    @Override
    public String notes(Schema schema) {
        String repl = switch (schema.ack()) {
            case NONE -> "";
            case LEADER -> "; async replication to 2 replicas";
            default -> "; async replication + WAIT " + waitReplicas + " (replica memory, not disk)";
        };
        return "indexes are app-maintained sorted sets / sets (one extra write each)" + repl;
    }

    @Override
    public String container() {
        return cfg.container();
    }

    @Override
    public String dataDir() {
        return cfg.dataDir();
    }

    @Override
    public void close() {
        if (replicaClient != null) {
            replicaClient.shutdown();
        }
        if (admin != null) {
            admin.close();
        }
        if (client != null) {
            client.shutdown();
        }
    }

    static Map<String, String> parseInfo(String info) {
        var m = new HashMap<String, String>();
        for (String line : info.split("\r?\n")) {
            int i = line.indexOf(':');
            if (i > 0 && !line.startsWith("#")) {
                m.put(line.substring(0, i), line.substring(i + 1).trim());
            }
        }
        return m;
    }

    private static final class RedisSession implements Session {
        private final StatefulRedisConnection<String, String> conn;
        private final RedisAsyncCommands<String, String> async;
        private final int indexes;
        private final int waitReplicas;

        RedisSession(StatefulRedisConnection<String, String> conn, int indexes, int waitReplicas) {
            this.conn = conn;
            this.async = conn.async();
            this.indexes = indexes;
            this.waitReplicas = waitReplicas;
        }

        /** The record and its index entries are sent back-to-back, so one record costs ~one round trip. */
        @Override
        public void insert(Rec r) throws Exception {
            var futures = new ArrayList<RedisFuture<?>>(2 + indexes);
            enqueue(r, futures);
            RedisFuture<Long> wait = enqueueWait();
            await(futures);
            checkWait(wait);
        }

        /** Pipelining: queue everything locally, flush once, then wait for all replies. */
        @Override
        public void insertBatch(List<Rec> batch) throws Exception {
            var futures = new ArrayList<RedisFuture<?>>(batch.size() * (1 + indexes));
            RedisFuture<Long> wait;
            conn.setAutoFlushCommands(false);
            try {
                for (Rec r : batch) {
                    enqueue(r, futures);
                }
                wait = enqueueWait(); // one WAIT covers every write before it on this connection
                conn.flushCommands();
            } finally {
                conn.setAutoFlushCommands(true);
            }
            await(futures);
            checkWait(wait);
        }

        private RedisFuture<Long> enqueueWait() {
            return waitReplicas == 0 ? null : async.waitForReplication(waitReplicas, 5_000);
        }

        private void checkWait(RedisFuture<Long> wait) throws Exception {
            if (wait != null) {
                long acked = wait.get(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                if (acked < waitReplicas) {
                    throw new IllegalStateException("WAIT: only " + acked + "/" + waitReplicas + " replicas acknowledged");
                }
            }
        }

        @Override
        public Rec get(String id) throws Exception {
            Map<String, String> h = async.hgetall("rec:" + id).get(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            return h == null || h.isEmpty() ? null : new Rec(id, Integer.parseInt(h.get("user_id")), Long.parseLong(h.get("ts")),
                    h.get("category"), Long.parseLong(h.get("amount")), h.get("payload"));
        }

        private void enqueue(Rec r, List<RedisFuture<?>> futures) {
            futures.add(async.hset("rec:" + r.id(), Map.of(
                    "user_id", Integer.toString(r.userId()),
                    "ts", Long.toString(r.ts()),
                    "category", r.category(),
                    "amount", Long.toString(r.amount()),
                    "payload", r.payload())));
            if (indexes >= 1) {
                futures.add(async.zadd("idx:user:" + r.userId(), (double) r.ts(), r.id()));
            }
            if (indexes >= 2) {
                futures.add(async.sadd("idx:cat:" + r.category(), r.id()));
            }
            if (indexes >= 3) {
                futures.add(async.zadd("idx:amount", (double) r.amount(), r.id()));
            }
        }

        private static void await(List<RedisFuture<?>> futures) throws Exception {
            for (RedisFuture<?> f : futures) {
                f.get(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS); // rethrows server errors (e.g. OOM) as ExecutionException
            }
        }

        @Override
        public void close() {
            conn.close();
        }
    }
}
