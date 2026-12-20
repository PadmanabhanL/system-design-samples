package com.dbbench.adapter.cassandra;

import com.datastax.oss.driver.api.core.ConsistencyLevel;
import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.DefaultConsistencyLevel;
import com.datastax.oss.driver.api.core.config.DefaultDriverOption;
import com.datastax.oss.driver.api.core.config.DriverConfigLoader;
import com.datastax.oss.driver.api.core.cql.AsyncResultSet;
import com.datastax.oss.driver.api.core.cql.PreparedStatement;
import com.datastax.oss.driver.api.core.cql.Row;
import com.datastax.oss.driver.api.core.cql.SimpleStatement;
import com.datastax.oss.driver.api.core.loadbalancing.NodeDistance;
import com.dbbench.adapter.DbAdapter;
import com.dbbench.adapter.Replication;
import com.dbbench.adapter.Schema;
import com.dbbench.adapter.Session;
import com.dbbench.config.BenchProperties;
import com.dbbench.config.Durability;
import com.dbbench.model.Rec;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;

/**
 * Wide-column store on an LSM tree: writes go to the commit log + memtable, flushed to immutable SSTables
 * and compacted later. Modelled the Cassandra way:
 * <ul>
 *   <li>index 1 = a second, denormalised query table {@code records_by_user ((user_id), ts, id)}</li>
 *   <li>index 2/3 = SAI (storage-attached) secondary indexes</li>
 * </ul>
 * "Batch" means many concurrent async writes, not a CQL BATCH: multi-partition batches are an anti-pattern.
 *
 * <p>Cluster (cassandra-repl): 3 peers, keyspace RF=3, no leader. The ack level is the consistency level:
 * the coordinator sends every write to all 3 replicas and answers after ONE / QUORUM / ALL of them confirm.
 * Only node 1 is reachable from the Mac (the others have container-internal IPs), so it coordinates every request.
 */
public final class CassandraAdapter implements DbAdapter {

    private static final Duration DDL_TIMEOUT = Duration.ofSeconds(60);
    private static final Duration COUNT_TIMEOUT = Duration.ofMinutes(5);
    private static final int COUNT_SLICES = 1024;
    private static final long COUNT_SLICE_WIDTH = 1L << 54;
    private static final long WRITE_WAIT_SECONDS = 30;

    private final BenchProperties.Endpoint cfg;
    private CqlSession session;
    private volatile PreparedStatement insertRecord;
    private volatile PreparedStatement insertByUser;
    private volatile PreparedStatement selectById;
    private volatile ConsistencyLevel consistency = DefaultConsistencyLevel.LOCAL_ONE;

    public CassandraAdapter(BenchProperties.Endpoint cfg) {
        this.cfg = cfg;
    }

    @Override
    public String name() {
        return "cassandra";
    }

    @Override
    public void open() {
        String[] hostPort = cfg.url().split(":");
        int port = Integer.parseInt(hostPort[1]);
        session = CqlSession.builder()
                .addContactPoint(new InetSocketAddress(hostPort[0], port))
                .withLocalDatacenter("datacenter1")
                // Ignore peers the driver discovers on container-internal IPs; the contact point coordinates everything.
                .withNodeDistanceEvaluator((node, dc) -> node.getEndPoint().resolve() instanceof InetSocketAddress a
                        && a.getPort() == port ? null : NodeDistance.IGNORED)
                .withConfigLoader(DriverConfigLoader.programmaticBuilder()
                        .withDuration(DefaultDriverOption.REQUEST_TIMEOUT, Duration.ofSeconds(10))
                        .withDuration(DefaultDriverOption.CONNECTION_INIT_QUERY_TIMEOUT, Duration.ofSeconds(10))
                        .withInt(DefaultDriverOption.CONNECTION_POOL_LOCAL_SIZE, 4)
                        .withInt(DefaultDriverOption.CONNECTION_MAX_REQUESTS, 2048)
                        .build())
                .build();
    }

    @Override
    public String version() {
        return session.execute("SELECT release_version FROM system.local").one().getString(0);
    }

    @Override
    public void prepare(Schema schema) {
        Replication.check(cfg, schema.ack());
        verifyCommitLogMode(schema.durability());
        if (cfg.replicated()) {
            long peers = session.execute("SELECT peer FROM system.peers").all().size();
            if (peers != cfg.nodeCount() - 1) {
                throw new IllegalStateException("expected " + (cfg.nodeCount() - 1) + " peers, found " + peers);
            }
        }
        consistency = switch (schema.ack()) {
            case NONE -> DefaultConsistencyLevel.LOCAL_ONE; // driver default
            case LEADER -> DefaultConsistencyLevel.ONE;     // no leader in Cassandra: "any one replica"
            case QUORUM -> DefaultConsistencyLevel.QUORUM;
            case ALL -> DefaultConsistencyLevel.ALL;
        };
        ddl("DROP KEYSPACE IF EXISTS bench");
        ddl("CREATE KEYSPACE bench WITH replication = {'class': 'SimpleStrategy', 'replication_factor': " + cfg.nodeCount() + "}");
        ddl("DROP TABLE IF EXISTS bench.records");
        ddl("DROP TABLE IF EXISTS bench.records_by_user");
        ddl("""
                CREATE TABLE bench.records (
                    id text PRIMARY KEY, user_id int, ts bigint, category text, amount bigint, payload text)""");
        insertRecord = session.prepare(
                "INSERT INTO bench.records (id, user_id, ts, category, amount, payload) VALUES (?, ?, ?, ?, ?, ?)");
        selectById = session.prepare("SELECT id, user_id, ts, category, amount, payload FROM bench.records WHERE id = ?");
        insertByUser = null;
        if (schema.secondaryIndexes() >= 1) {
            ddl("""
                    CREATE TABLE bench.records_by_user (
                        user_id int, ts bigint, id text, category text, amount bigint, payload text,
                        PRIMARY KEY ((user_id), ts, id))""");
            insertByUser = session.prepare(
                    "INSERT INTO bench.records_by_user (user_id, ts, id, category, amount, payload) VALUES (?, ?, ?, ?, ?, ?)");
        }
        if (schema.secondaryIndexes() >= 2) {
            ddl("CREATE INDEX records_category ON bench.records (category) USING 'sai'");
        }
        if (schema.secondaryIndexes() >= 3) {
            ddl("CREATE INDEX records_amount ON bench.records (amount) USING 'sai'");
        }
    }

    /**
     * Commit-log sync mode is static config (cassandra.yaml), not settable per session. The container entrypoint
     * sets it from BENCH_DURABILITY; here we only check that the running node matches what the run claims.
     */
    private void verifyCommitLogMode(Durability durability) {
        Row row = session.execute("SELECT value FROM system_views.settings WHERE name = 'commitlog_sync'").one();
        String mode = row == null ? "?" : row.getString(0);
        boolean ok = switch (durability) {
            case SHIPPED, RELAXED -> "periodic".equals(mode); // periodic (10s) already acks before fsync
            case STRICT -> "batch".equals(mode);
        };
        if (!ok) {
            throw new IllegalStateException("Cassandra commitlog_sync=" + mode + " does not match durability=" + durability
                    + ". Recreate the container with: scripts/bench.sh cassandra --bench.durability=" + durability.name().toLowerCase());
        }
    }

    private void ddl(String cql) {
        session.execute(SimpleStatement.newInstance(cql).setTimeout(DDL_TIMEOUT));
    }

    @Override
    public Session newSession() {
        PreparedStatement rec = insertRecord;
        PreparedStatement byUser = insertByUser;
        PreparedStatement byId = selectById;
        ConsistencyLevel cl = consistency;
        return new Session() {
            @Override
            public void insert(Rec r) throws Exception {
                var futures = new ArrayList<CompletionStage<AsyncResultSet>>(2);
                enqueue(r, futures);
                await(futures);
            }

            @Override
            public void insertBatch(List<Rec> batch) throws Exception {
                var futures = new ArrayList<CompletionStage<AsyncResultSet>>(batch.size() * 2);
                for (Rec r : batch) {
                    enqueue(r, futures);
                }
                await(futures);
            }

            private void enqueue(Rec r, List<CompletionStage<AsyncResultSet>> futures) {
                futures.add(session.executeAsync(rec.bind(r.id(), r.userId(), r.ts(), r.category(), r.amount(), r.payload())
                        .setConsistencyLevel(cl)));
                if (byUser != null) {
                    futures.add(session.executeAsync(byUser.bind(r.userId(), r.ts(), r.id(), r.category(), r.amount(), r.payload())
                            .setConsistencyLevel(cl)));
                }
            }

            @Override
            public Rec get(String id) {
                Row row = session.execute(byId.bind(id).setConsistencyLevel(cl)).one();
                return row == null ? null : new Rec(row.getString(0), row.getInt(1), row.getLong(2), row.getString(3),
                        row.getLong(4), row.getString(5));
            }

            @Override
            public void close() {
                // CqlSession is shared and thread-safe
            }
        };
    }

    private static void await(List<CompletionStage<AsyncResultSet>> futures) throws Exception {
        for (CompletionStage<AsyncResultSet> f : futures) {
            f.toCompletableFuture().get(WRITE_WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Override
    public long count() {
        // One count(*) over millions of rows exceeds the server-side read timeout, so count slice by slice
        // over the token ring (1024 slices of 2^54 tokens each; the last ends exactly at Long.MAX_VALUE).
        long total = 0;
        for (int i = 0; i < COUNT_SLICES; i++) {
            long lo = Long.MIN_VALUE + (long) i * COUNT_SLICE_WIDTH;
            long hi = i == COUNT_SLICES - 1 ? Long.MAX_VALUE : lo + COUNT_SLICE_WIDTH - 1;
            total += session.execute(SimpleStatement.newInstance(
                            "SELECT count(*) FROM bench.records WHERE token(id) >= ? AND token(id) <= ?", lo, hi)
                    .setTimeout(COUNT_TIMEOUT)).one().getLong(0);
        }
        return total;
    }

    /** Only flushed SSTables are counted; recent writes may still sit in the memtable + commit log. */
    @Override
    public Map<String, Long> footprint() {
        var m = new LinkedHashMap<String, Long>();
        try {
            for (Row row : session.execute(
                    "SELECT table_name, mebibytes FROM system_views.disk_usage WHERE keyspace_name = 'bench' ALLOW FILTERING")) {
                m.put("sstable_" + row.getString("table_name") + "_bytes", row.getLong("mebibytes") * 1024 * 1024);
            }
        } catch (RuntimeException e) {
            // virtual table layout varies by version; container data-dir size still covers disk usage
        }
        return m;
    }

    @Override
    public String notes(Schema schema) {
        return "index1 = denormalised table records_by_user (2x writes), index2/3 = SAI; commitlog "
                + (schema.durability() == Durability.STRICT ? "batch (fsync before ack)" : "periodic 10s (ack before fsync)")
                + (cfg.replicated() ? "; RF=" + cfg.nodeCount() + ", CL=" + consistency : "");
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
        if (session != null) {
            session.close();
        }
    }
}
