package com.dbbench.adapter.postgres;

import com.dbbench.adapter.Schema;
import com.dbbench.adapter.jdbc.JdbcAdapter;
import com.dbbench.config.BenchProperties;
import com.dbbench.config.Durability;
import com.dbbench.config.ReplicationAck;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * B-tree + heap storage, WAL, MVCC. Single inserts run in autocommit (one WAL flush per row);
 * batches run as one transaction using the driver's multi-row rewrite (reWriteBatchedInserts=true).
 *
 * <p>Cluster (postgres-repl): one primary streaming WAL to two hot standbys (replica1, replica2).
 * The ack level is synchronous_standby_names on the primary: empty = async, "ANY 1 (...)" = quorum, "ANY 2 (...)" = all.
 * With synchronous_commit=on the primary waits until the standby has FLUSHED the WAL, not until it has replayed it,
 * so even a synchronous replica can briefly serve stale reads.
 */
public final class PostgresAdapter extends JdbcAdapter {

    static final String CREATE_TABLE = """
            CREATE TABLE records (
                id       TEXT PRIMARY KEY,
                user_id  INT    NOT NULL,
                ts       BIGINT NOT NULL,
                category TEXT   NOT NULL,
                amount   BIGINT NOT NULL,
                payload  TEXT   NOT NULL
            )""";
    static final List<String> SECONDARY_INDEXES = List.of(
            "CREATE INDEX records_user_ts ON records (user_id, ts)",
            "CREATE INDEX records_category ON records (category)",
            "CREATE INDEX records_amount ON records (amount)");

    public PostgresAdapter(BenchProperties.Endpoint cfg) {
        super(cfg);
    }

    @Override
    public String name() {
        return "postgres";
    }

    @Override
    protected String versionSql() {
        return "SHOW server_version";
    }

    @Override
    protected List<String> ddl(Schema schema) {
        var sql = new ArrayList<String>();
        sql.add("DROP TABLE IF EXISTS records");
        sql.add(CREATE_TABLE);
        sql.addAll(SECONDARY_INDEXES.subList(0, schema.secondaryIndexes()));
        return sql;
    }

    private static final long STANDBY_WAIT_MS = 60_000;

    @Override
    protected void beforeDdl(Statement admin, Schema schema) throws SQLException {
        if (schema.ack() == ReplicationAck.NONE) {
            return;
        }
        if (schema.durability() == Durability.RELAXED && schema.ack() != ReplicationAck.LEADER) {
            throw new UnsupportedOperationException("synchronous_commit=off skips waiting for standbys; relaxed only works with ack=leader");
        }
        String standbys = switch (schema.ack()) {
            case LEADER -> "";
            case QUORUM -> "ANY 1 (replica1, replica2)";
            case ALL -> "ANY 2 (replica1, replica2)";
            case NONE -> throw new IllegalStateException();
        };
        admin.execute("ALTER SYSTEM SET synchronous_standby_names = '" + standbys + "'");
        admin.execute("SELECT pg_reload_conf()");
        waitForStandbys(schema.ack());
    }

    /** Don't start measuring until both standbys stream and the primary reports the requested sync state. */
    private void waitForStandbys(ReplicationAck ack) throws SQLException {
        int expectedSync = ack == ReplicationAck.LEADER ? 0 : 2;
        long deadline = System.currentTimeMillis() + STANDBY_WAIT_MS;
        String last = "";
        while (System.currentTimeMillis() < deadline) {
            long streaming = queryLong("SELECT count(*) FROM pg_stat_replication WHERE state = 'streaming'");
            long sync = queryLong("SELECT count(*) FROM pg_stat_replication WHERE sync_state IN ('sync', 'quorum')");
            last = "streaming=" + streaming + " sync=" + sync;
            if (streaming == cfg.nodeCount() - 1 && sync == expectedSync) {
                return;
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        throw new IllegalStateException("standbys not ready for ack=" + ack + " (" + last + ")");
    }

    /** Start each run from a clean checkpoint so the previous run's WAL doesn't trigger one mid-run. */
    @Override
    protected void afterDdl(Statement admin, Schema schema) throws SQLException {
        admin.execute("CHECKPOINT");
    }

    /** Postgres ships with synchronous_commit=on, so SHIPPED and STRICT are the same here. */
    @Override
    protected List<String> sessionInit(Schema schema) {
        return List.of("SET synchronous_commit = " + (schema.durability() == Durability.RELAXED ? "off" : "on"));
    }

    @Override
    public String notes(Schema schema) {
        return switch (schema.ack()) {
            case NONE -> "";
            case LEADER -> "async streaming replication to 2 standbys";
            case QUORUM -> "sync replication ANY 1 of 2 standbys (WAL flushed, not yet replayed)";
            case ALL -> "sync replication ANY 2 of 2 standbys (WAL flushed, not yet replayed)";
        };
    }

    @Override
    public Map<String, Long> footprint() throws SQLException {
        var m = new LinkedHashMap<String, Long>();
        m.put("table_bytes", queryLong("SELECT pg_table_size('records')"));
        m.put("index_bytes", queryLong("SELECT pg_indexes_size('records')"));
        m.put("total_bytes", queryLong("SELECT pg_total_relation_size('records')"));
        return m;
    }
}
