package com.dbbench.adapter.cockroach;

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
 * Distributed SQL (Postgres wire protocol) on an LSM engine (Pebble), every write replicated through Raft,
 * SERIALIZABLE by default. Single node: pays for consensus and MVCC timestamps without any scale-out benefit.
 */
public final class CockroachAdapter extends JdbcAdapter {

    private static final String CREATE_TABLE = """
            CREATE TABLE records (
                id       STRING PRIMARY KEY,
                user_id  INT4   NOT NULL,
                ts       INT8   NOT NULL,
                category STRING NOT NULL,
                amount   INT8   NOT NULL,
                payload  STRING NOT NULL
            )""";
    private static final List<String> SECONDARY_INDEXES = List.of(
            "CREATE INDEX records_user_ts ON records (user_id, ts)",
            "CREATE INDEX records_category ON records (category)",
            "CREATE INDEX records_amount ON records (amount)");

    public CockroachAdapter(BenchProperties.Endpoint cfg) {
        super(cfg);
    }

    @Override
    public String name() {
        return "cockroach";
    }

    /**
     * The Raft log is fsynced on every commit and there is no per-session "ack before fsync" switch.
     * The only way to skip the sync is a test-only, interlocked cluster setting, so RELAXED is not offered:
     * failing is more honest than labelling a run with a durability level it didn't have.
     */
    @Override
    protected void beforeDdl(Statement admin, Schema schema) throws SQLException {
        if (schema.durability() == Durability.RELAXED) {
            throw new UnsupportedOperationException(
                    "CockroachDB always fsyncs its Raft log; durability=relaxed is not available (use shipped or strict)");
        }
        if (cfg.replicated()) {
            // Raft commits on a majority of replicas; there is no "leader only" or "all replicas" write mode.
            if (schema.ack() != ReplicationAck.QUORUM) {
                throw new UnsupportedOperationException("CockroachDB Raft always acks on a majority; only ack=quorum exists");
            }
            // crdb_internal is locked by default since v26; opt in on the admin connection only (never the measured ones).
            admin.execute("SET allow_unsafe_internals = true");
            long deadline = System.currentTimeMillis() + 90_000;
            long live = 0;
            while ((live = queryLong("SELECT count(*) FROM crdb_internal.gossip_liveness WHERE NOT draining AND NOT decommissioning"))
                    != cfg.nodeCount()) {
                if (System.currentTimeMillis() > deadline) {
                    throw new IllegalStateException("expected " + cfg.nodeCount() + " live nodes, found " + live);
                }
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    @Override
    protected List<String> ddl(Schema schema) {
        var sql = new ArrayList<String>();
        sql.add("DROP TABLE IF EXISTS records");
        sql.add(CREATE_TABLE);
        sql.addAll(SECONDARY_INDEXES.subList(0, schema.secondaryIndexes()));
        return sql;
    }

    @Override
    public Map<String, Long> footprint() {
        var m = new LinkedHashMap<String, Long>();
        try {
            m.put("range_bytes", queryLong("SELECT coalesce(sum(range_size), 0)::INT8 FROM [SHOW RANGES FROM TABLE records WITH DETAILS]"));
        } catch (SQLException e) {
            // SHOW RANGES output changes between versions; the container data-dir size still covers disk usage
        }
        return m;
    }

    @Override
    public String notes(Schema schema) {
        return "Raft log fsync on every commit (shipped == strict); SERIALIZABLE isolation"
                + (cfg.replicated() ? "; 3 replicas, Raft majority commit" : "");
    }
}
