package com.dbbench.adapter.clickhouse;

import com.dbbench.adapter.Schema;
import com.dbbench.adapter.jdbc.JdbcAdapter;
import com.dbbench.config.BenchProperties;
import com.dbbench.config.Durability;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * Columnar OLAP store (MergeTree). Every INSERT becomes an immutable "part" on disk that background merges combine,
 * so it is built for few large inserts, not many small ones. No unique primary key and no transactions:
 * the ORDER BY key is a sparse index, and "secondary indexes" are data-skipping indexes.
 *
 * <p>Since 26.x the server buffers inserts by default (async_insert=1) and acknowledges once the buffer is flushed
 * (50-200 ms adaptive), turning many small inserts into a few parts. Durability levels map onto that:
 * <ul>
 *   <li>SHIPPED: server defaults (async insert, wait for flush; parts are not fsynced)</li>
 *   <li>RELAXED: async insert, acknowledged on receipt (wait_for_async_insert=0)</li>
 *   <li>STRICT: synchronous insert, one part per INSERT, fsynced</li>
 * </ul>
 */
public final class ClickHouseAdapter extends JdbcAdapter {

    public ClickHouseAdapter(BenchProperties.Endpoint cfg) {
        super(cfg);
    }

    @Override
    public String name() {
        return "clickhouse";
    }

    @Override
    protected List<String> ddl(Schema schema) {
        int idx = schema.secondaryIndexes();
        var columns = new StringBuilder("""
                id String,
                user_id UInt32,
                ts Int64,
                category LowCardinality(String),
                amount Int64,
                payload String""");
        if (idx >= 2) {
            columns.append(",\n INDEX idx_category category TYPE set(64) GRANULARITY 4");
        }
        if (idx >= 3) {
            columns.append(",\n INDEX idx_amount amount TYPE minmax GRANULARITY 4");
        }
        // Index 1 = the sort key itself: data is physically ordered by (user_id, ts).
        String orderBy = idx >= 1 ? "(user_id, ts)" : "id";
        String settings = schema.durability() == Durability.STRICT
                ? " SETTINGS fsync_after_insert = 1, fsync_part_directory = 1" : "";
        return List.of(
                "DROP TABLE IF EXISTS records SYNC",
                "CREATE TABLE records (" + columns + ") ENGINE = MergeTree ORDER BY " + orderBy + settings);
    }

    /** Insert behaviour is a per-connection server setting, passed by the JDBC driver as clickhouse_setting_*. */
    @Override
    protected Connection connect() throws SQLException {
        var props = new Properties();
        props.setProperty("user", cfg.user());
        props.setProperty("password", cfg.password());
        Schema s = schema;
        if (s != null) {
            switch (s.durability()) {
                case SHIPPED -> { /* server defaults */ }
                case RELAXED -> {
                    props.setProperty("clickhouse_setting_async_insert", "1");
                    props.setProperty("clickhouse_setting_wait_for_async_insert", "0");
                }
                case STRICT -> props.setProperty("clickhouse_setting_async_insert", "0");
            }
        }
        return DriverManager.getConnection(cfg.url(), props);
    }

    /** With RELAXED, acknowledged rows may still sit in the async buffer; flush it so the count is honest. */
    @Override
    public long count() throws SQLException {
        try (Statement st = admin.createStatement()) {
            st.execute("SYSTEM FLUSH ASYNC INSERT QUEUE");
        }
        return super.count();
    }

    @Override
    protected boolean transactionalBatches() {
        return false;
    }

    @Override
    public Map<String, Long> footprint() throws SQLException {
        String where = " FROM system.parts WHERE database = currentDatabase() AND table = 'records' AND active";
        var m = new LinkedHashMap<String, Long>();
        m.put("active_parts", queryLong("SELECT count()" + where));
        m.put("bytes_on_disk", queryLong("SELECT sum(bytes_on_disk)" + where));
        m.put("compressed_bytes", queryLong("SELECT sum(data_compressed_bytes)" + where));
        m.put("uncompressed_bytes", queryLong("SELECT sum(data_uncompressed_bytes)" + where));
        return m;
    }

    @Override
    public String notes(Schema schema) {
        return "no unique PK, no transactions; index1 = ORDER BY (user_id, ts), index2/3 = data-skipping indexes; inserts: "
                + switch (schema.durability()) {
                    case SHIPPED -> "server-side async buffer, ack after flush, no fsync";
                    case RELAXED -> "server-side async buffer, ack on receipt";
                    case STRICT -> "synchronous, one part per INSERT, fsync";
                };
    }
}
