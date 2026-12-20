package com.dbbench.adapter.jdbc;

import com.dbbench.adapter.DbAdapter;
import com.dbbench.adapter.Replication;
import com.dbbench.adapter.Schema;
import com.dbbench.adapter.Session;
import com.dbbench.config.BenchProperties;
import com.dbbench.model.Rec;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/** Shared plumbing for SQL databases. Subclasses supply DDL, per-session settings and footprint queries. */
public abstract class JdbcAdapter implements DbAdapter {

    protected static final String INSERT =
            "INSERT INTO records (id, user_id, ts, category, amount, payload) VALUES (?, ?, ?, ?, ?, ?)";
    protected static final String SELECT_BY_ID =
            "SELECT id, user_id, ts, category, amount, payload FROM records WHERE id = ?";

    protected final BenchProperties.Endpoint cfg;
    protected Connection admin;
    protected volatile Schema schema;

    protected JdbcAdapter(BenchProperties.Endpoint cfg) {
        this.cfg = cfg;
    }

    /** DROP + CREATE + indexes for the given schema. */
    protected abstract List<String> ddl(Schema schema);

    /** Statements run on every new worker connection (e.g. durability settings). */
    protected List<String> sessionInit(Schema schema) {
        return List.of();
    }

    /** Runs before the DDL, e.g. to apply server-wide settings. */
    protected void beforeDdl(Statement admin, Schema schema) throws SQLException {}

    /** Runs after the DDL, e.g. a checkpoint so each run starts clean. */
    protected void afterDdl(Statement admin, Schema schema) throws SQLException {}

    /** Whether batches are wrapped in a transaction (false for DBs without transactions). */
    protected boolean transactionalBatches() {
        return true;
    }

    protected String versionSql() {
        return "SELECT version()";
    }

    protected String countSql() {
        return "SELECT count(*) FROM records";
    }

    protected Connection connect() throws SQLException {
        return DriverManager.getConnection(cfg.url(), cfg.user(), cfg.password());
    }

    @Override
    public void open() throws SQLException {
        admin = connect();
    }

    @Override
    public String version() throws SQLException {
        return queryString(versionSql());
    }

    @Override
    public void prepare(Schema schema) throws SQLException {
        Replication.check(cfg, schema.ack());
        this.schema = schema;
        try (Statement st = admin.createStatement()) {
            beforeDdl(st, schema);
            for (String sql : ddl(schema)) {
                st.execute(sql);
            }
            afterDdl(st, schema);
        }
    }

    @Override
    public Session newSession() throws SQLException {
        Connection c = connect();
        try (Statement st = c.createStatement()) {
            for (String sql : sessionInit(schema)) {
                st.execute(sql);
            }
        }
        return new JdbcSession(c, transactionalBatches());
    }

    /** Read-only session on the replica (e.g. a Postgres hot standby). */
    @Override
    public Session newReplicaSession() throws SQLException {
        if (cfg.replicaUrl() == null || cfg.replicaUrl().isBlank()) {
            throw new UnsupportedOperationException(name() + ": no replica-url configured");
        }
        return new JdbcSession(DriverManager.getConnection(cfg.replicaUrl(), cfg.user(), cfg.password()), transactionalBatches());
    }

    @Override
    public long count() throws SQLException {
        return queryLong(countSql());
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
        try {
            if (admin != null) {
                admin.close();
            }
        } catch (SQLException ignored) {
            // shutting down
        }
    }

    protected long queryLong(String sql) throws SQLException {
        try (Statement st = admin.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : 0;
        }
    }

    protected String queryString(String sql) throws SQLException {
        try (Statement st = admin.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : "?";
        }
    }

    /** Single inserts run in autocommit; batches use the driver's batch API, optionally in one transaction. */
    private static final class JdbcSession implements Session {
        private final Connection conn;
        private final PreparedStatement insert;
        private final boolean transactional;
        private PreparedStatement select;

        JdbcSession(Connection conn, boolean transactional) throws SQLException {
            this.conn = conn;
            this.insert = conn.prepareStatement(INSERT);
            this.transactional = transactional;
        }

        @Override
        public void insert(Rec r) throws SQLException {
            if (transactional && !conn.getAutoCommit()) {
                conn.setAutoCommit(true);
            }
            bind(r);
            insert.executeUpdate();
        }

        @Override
        public void insertBatch(List<Rec> batch) throws SQLException {
            if (transactional && conn.getAutoCommit()) {
                conn.setAutoCommit(false);
            }
            try {
                for (Rec r : batch) {
                    bind(r);
                    insert.addBatch();
                }
                insert.executeBatch();
                if (transactional) {
                    conn.commit();
                }
            } catch (SQLException e) {
                insert.clearBatch();
                if (transactional) {
                    conn.rollback();
                }
                throw e;
            }
        }

        @Override
        public Rec get(String id) throws SQLException {
            if (select == null) {
                select = conn.prepareStatement(SELECT_BY_ID);
            }
            select.setString(1, id);
            try (ResultSet rs = select.executeQuery()) {
                return rs.next()
                        ? new Rec(rs.getString(1), rs.getInt(2), rs.getLong(3), rs.getString(4), rs.getLong(5), rs.getString(6))
                        : null;
            }
        }

        private void bind(Rec r) throws SQLException {
            insert.setString(1, r.id());
            insert.setInt(2, r.userId());
            insert.setLong(3, r.ts());
            insert.setString(4, r.category());
            insert.setLong(5, r.amount());
            insert.setString(6, r.payload());
        }

        @Override
        public void close() throws SQLException {
            insert.close();
            if (select != null) {
                select.close();
            }
            conn.close();
        }
    }
}
