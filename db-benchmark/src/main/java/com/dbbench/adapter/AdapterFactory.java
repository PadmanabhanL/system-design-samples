package com.dbbench.adapter;

import com.dbbench.adapter.cassandra.CassandraAdapter;
import com.dbbench.adapter.clickhouse.ClickHouseAdapter;
import com.dbbench.adapter.cockroach.CockroachAdapter;
import com.dbbench.adapter.dynamodb.DynamoDbAdapter;
import com.dbbench.adapter.memcached.MemcachedAdapter;
import com.dbbench.adapter.mongo.MongoAdapter;
import com.dbbench.adapter.postgres.PostgresAdapter;
import com.dbbench.adapter.redis.RedisAdapter;
import com.dbbench.config.BenchProperties;
import java.util.List;

public final class AdapterFactory {

    public static final List<String> SUPPORTED =
            List.of("postgres", "redis", "mongo", "cassandra", "cockroach", "memcached", "clickhouse", "dynamodb",
                    "postgres-repl", "redis-repl", "mongo-repl", "cassandra-repl", "cockroach-repl");

    private AdapterFactory() {}

    public static DbAdapter create(BenchProperties p) {
        String db = p.db().toLowerCase();
        // "<db>-repl" = same adapter, pointed at a 3-node cluster (bench.dbs.<db>-repl).
        String engine = db.endsWith("-repl") ? db.substring(0, db.length() - "-repl".length()) : db;
        return switch (engine) {
            case "postgres" -> new PostgresAdapter(p.endpoint(db));
            case "redis" -> new RedisAdapter(p.endpoint(db));
            case "mongo" -> new MongoAdapter(p.endpoint(db));
            case "cassandra" -> new CassandraAdapter(p.endpoint(db));
            case "cockroach" -> new CockroachAdapter(p.endpoint(db));
            case "memcached" -> new MemcachedAdapter(p.endpoint(db));
            case "clickhouse" -> new ClickHouseAdapter(p.endpoint(db));
            case "dynamodb" -> new DynamoDbAdapter(p.endpoint(db));
            default -> throw new IllegalArgumentException("Unknown bench.db: " + p.db() + " (supported: " + SUPPORTED + ")");
        };
    }
}
