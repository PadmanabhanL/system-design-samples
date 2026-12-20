package com.dbbench.adapter.memcached;

import com.dbbench.adapter.DbAdapter;
import com.dbbench.adapter.Replication;
import com.dbbench.adapter.Schema;
import com.dbbench.adapter.Session;
import com.dbbench.config.BenchProperties;
import com.dbbench.data.DataGenerator;
import com.dbbench.model.Rec;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAccumulator;
import net.spy.memcached.AddrUtil;
import net.spy.memcached.ConnectionFactoryBuilder;
import net.spy.memcached.FailureMode;
import net.spy.memcached.MemcachedClient;

/**
 * Pure in-memory cache: a multi-threaded hash table with slab allocation and LRU eviction.
 * No persistence, no indexes, no queries beyond get-by-key. When memory is full it silently evicts old items,
 * so count() actually fetches every written key to see how many are still retrievable.
 */
public final class MemcachedAdapter implements DbAdapter {

    private static final long WAIT_SECONDS = 30;
    private static final int COUNT_CHUNK = 1000;

    private final BenchProperties.Endpoint cfg;
    private MemcachedClient admin;
    private volatile DataGenerator gen;
    /** Highest record index written; ids are dense (0..n), so count() can probe them all. */
    private final LongAccumulator maxIndex = new LongAccumulator(Math::max, -1);

    public MemcachedAdapter(BenchProperties.Endpoint cfg) {
        this.cfg = cfg;
    }

    @Override
    public String name() {
        return "memcached";
    }

    /** Blocks until the connection is up: spymemcached otherwise queues ops and warns while connecting. */
    private MemcachedClient connect() throws IOException {
        var client = new MemcachedClient(new ConnectionFactoryBuilder()
                .setProtocol(ConnectionFactoryBuilder.Protocol.BINARY)
                .setFailureMode(FailureMode.Retry)
                .setOpTimeout(10_000)
                .build(), AddrUtil.getAddresses(cfg.url()));
        if (client.getVersions().isEmpty()) {
            client.shutdown();
            throw new IOException("memcached not reachable at " + cfg.url());
        }
        return client;
    }

    @Override
    public void open() throws IOException {
        admin = connect();
    }

    @Override
    public void bind(DataGenerator gen) {
        this.gen = gen;
    }

    @Override
    public String version() {
        return admin.getVersions().values().stream().findFirst().orElse("?");
    }

    @Override
    public void prepare(Schema schema) throws Exception {
        Replication.check(cfg, schema.ack());
        admin.flush().get(WAIT_SECONDS, TimeUnit.SECONDS);
        maxIndex.reset();
    }

    @Override
    public Session newSession() throws IOException {
        MemcachedClient client = connect(); // one connection per worker, like the other adapters
        return new Session() {
            @Override
            public void insert(Rec r) throws Exception {
                check(r, client.set(key(r), 0, encode(r)));
            }

            /** spymemcached pipelines ops on the connection: send them all, then wait. */
            @Override
            public void insertBatch(List<Rec> batch) throws Exception {
                var futures = new ArrayList<Future<Boolean>>(batch.size());
                for (Rec r : batch) {
                    futures.add(client.set(key(r), 0, encode(r)));
                }
                for (int i = 0; i < batch.size(); i++) {
                    check(batch.get(i), futures.get(i));
                }
            }

            @Override
            public Rec get(String id) {
                Object v = client.get("rec:" + id);
                return v == null ? null : decode(id, (String) v);
            }

            @Override
            public void close() {
                client.shutdown(5, TimeUnit.SECONDS);
            }
        };
    }

    private void check(Rec r, Future<Boolean> f) throws Exception {
        if (!Boolean.TRUE.equals(f.get(WAIT_SECONDS, TimeUnit.SECONDS))) {
            throw new IllegalStateException("memcached did not store " + r.id());
        }
        maxIndex.accumulate(gen.indexOf(r));
    }

    private static String key(Rec r) {
        return "rec:" + r.id();
    }

    /** No document model: the application packs and unpacks the value itself. */
    private static String encode(Rec r) {
        return r.userId() + "|" + r.ts() + "|" + r.category() + "|" + r.amount() + "|" + r.payload();
    }

    /** Inverse of encode(): userId|ts|category|amount|payload (payload is alphanumeric, so '|' never occurs in it). */
    private static Rec decode(String id, String v) {
        String[] f = v.split("\\|", 5);
        return new Rec(id, Integer.parseInt(f[0]), Long.parseLong(f[1]), f[2], Long.parseLong(f[3]), f[4]);
    }

    @Override
    public long count() {
        long found = 0;
        long max = maxIndex.get();
        var keys = new ArrayList<String>(COUNT_CHUNK);
        for (long i = 0; i <= max; i++) {
            keys.add("rec:" + gen.keyOf(i));
            if (keys.size() == COUNT_CHUNK || i == max) {
                found += admin.getBulk(keys).size();
                keys.clear();
            }
        }
        return found;
    }

    @Override
    public Map<String, Long> footprint() {
        Map<String, String> stats = admin.getStats().values().stream().findFirst().orElse(Map.of());
        var m = new LinkedHashMap<String, Long>();
        for (String key : List.of("bytes", "curr_items", "evictions", "limit_maxbytes")) {
            if (stats.containsKey(key)) {
                m.put(key, Long.parseLong(stats.get(key)));
            }
        }
        return m;
    }

    @Override
    public String notes(Schema schema) {
        return "no persistence (durability setting has no effect); no secondary indexes"
                + (schema.secondaryIndexes() > 0 ? " (requested " + schema.secondaryIndexes() + ", ignored)" : "")
                + "; evicts silently when full";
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
        if (admin != null) {
            admin.shutdown(5, TimeUnit.SECONDS);
        }
    }
}
