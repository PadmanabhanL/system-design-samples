package com.dbbench.adapter.mongo;

import com.dbbench.adapter.DbAdapter;
import com.dbbench.adapter.Replication;
import com.dbbench.adapter.Schema;
import com.dbbench.adapter.Session;
import com.dbbench.config.BenchProperties;
import com.dbbench.config.ReplicationAck;
import com.dbbench.model.Rec;
import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.WriteConcern;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.IndexModel;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.InsertManyOptions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;

/**
 * Document store on WiredTiger (B-tree, with a journal). Runs as a single-node replica set, as in production
 * (transactions need one). Durability is the write concern: w:1/j:false acks from memory, majority+j waits for the journal.
 *
 * <p>Cluster (mongo-repl): 3-member replica set; the ack level is the write concern (w:1 / w:majority / w:3, all journaled).
 * Secondaries replicate by tailing the primary's oplog.
 */
public final class MongoAdapter implements DbAdapter {

    private static final List<IndexModel> SECONDARY_INDEXES = List.of(
            new IndexModel(Indexes.ascending("userId", "ts")),
            new IndexModel(Indexes.ascending("category")),
            new IndexModel(Indexes.ascending("amount")));

    private final BenchProperties.Endpoint cfg;
    private MongoClient client;
    private MongoDatabase db;
    private volatile MongoCollection<Document> records;
    private volatile ReplicationAck ack = ReplicationAck.NONE;
    private MongoClient replicaClient;

    public MongoAdapter(BenchProperties.Endpoint cfg) {
        this.cfg = cfg;
    }

    @Override
    public String name() {
        return "mongo";
    }

    @Override
    public void open() {
        client = MongoClients.create(MongoClientSettings.builder()
                .applyConnectionString(new ConnectionString(cfg.url()))
                .applyToConnectionPoolSettings(b -> b.maxSize(128))
                .build());
        db = client.getDatabase("bench");
        db.runCommand(new Document("ping", 1));
    }

    @Override
    public String version() {
        return db.runCommand(new Document("buildInfo", 1)).getString("version");
    }

    @Override
    public void prepare(Schema schema) throws InterruptedException {
        Replication.check(cfg, schema.ack());
        ack = schema.ack();
        if (cfg.replicated()) {
            waitForMembers();
        }
        db.getCollection("records").drop();
        db.createCollection("records");
        MongoCollection<Document> c = db.getCollection("records");
        if (schema.secondaryIndexes() > 0) {
            c.createIndexes(SECONDARY_INDEXES.subList(0, schema.secondaryIndexes()));
        }
        records = switch (schema.ack()) {
            case NONE -> switch (schema.durability()) {
                case SHIPPED -> c; // replica-set default: w:majority (journaled)
                case RELAXED -> c.withWriteConcern(WriteConcern.W1.withJournal(false));
                case STRICT -> c.withWriteConcern(WriteConcern.MAJORITY.withJournal(true));
            };
            case LEADER -> c.withWriteConcern(WriteConcern.W1.withJournal(true));
            case QUORUM -> c.withWriteConcern(WriteConcern.MAJORITY.withJournal(true));
            case ALL -> c.withWriteConcern(new WriteConcern(cfg.nodeCount()).withJournal(true));
        };
    }

    /** All members must be PRIMARY (1) or SECONDARY (2) before measuring, otherwise w:3 just times out. */
    private void waitForMembers() throws InterruptedException {
        long deadline = System.currentTimeMillis() + 90_000;
        long healthy = 0;
        while (System.currentTimeMillis() < deadline) {
            Document status = client.getDatabase("admin").runCommand(new Document("replSetGetStatus", 1));
            healthy = status.getList("members", Document.class).stream()
                    .filter(m -> m.getInteger("state") == 1 || m.getInteger("state") == 2).count();
            if (healthy == cfg.nodeCount()) {
                return;
            }
            Thread.sleep(500);
        }
        throw new IllegalStateException("replica set has " + healthy + "/" + cfg.nodeCount() + " healthy members");
    }

    @Override
    public Session newSession() {
        return session(records);
    }

    /** Direct connection to one secondary (readPreference=secondaryPreferred in replica-url). */
    @Override
    public synchronized Session newReplicaSession() {
        if (cfg.replicaUrl() == null || cfg.replicaUrl().isBlank()) {
            throw new UnsupportedOperationException("mongo: no replica-url configured");
        }
        if (replicaClient == null) {
            replicaClient = MongoClients.create(cfg.replicaUrl());
        }
        return session(replicaClient.getDatabase("bench").getCollection("records"));
    }

    private static Session session(MongoCollection<Document> c) {
        return new Session() {
            @Override
            public void insert(Rec r) {
                c.insertOne(toDoc(r));
            }

            @Override
            public void insertBatch(List<Rec> batch) {
                var docs = new ArrayList<Document>(batch.size());
                for (Rec r : batch) {
                    docs.add(toDoc(r));
                }
                c.insertMany(docs, new InsertManyOptions().ordered(false));
            }

            @Override
            public Rec get(String id) {
                Document d = c.find(Filters.eq("_id", id)).first();
                return d == null ? null : new Rec(d.getString("_id"), d.getInteger("userId"), d.getLong("ts"),
                        d.getString("category"), d.getLong("amount"), d.getString("payload"));
            }

            @Override
            public void close() {
                // pooled client is shared
            }
        };
    }

    private static Document toDoc(Rec r) {
        return new Document("_id", r.id())
                .append("userId", r.userId())
                .append("ts", r.ts())
                .append("category", r.category())
                .append("amount", r.amount())
                .append("payload", r.payload());
    }

    @Override
    public long count() {
        return records.countDocuments();
    }

    @Override
    public Map<String, Long> footprint() {
        Document stats = records.aggregate(List.of(
                new Document("$collStats", new Document("storageStats", new Document())))).first();
        var m = new LinkedHashMap<String, Long>();
        if (stats != null) {
            Document s = stats.get("storageStats", Document.class);
            for (String key : List.of("size", "storageSize", "totalIndexSize")) {
                Object v = s.get(key);
                if (v instanceof Number n) {
                    m.put(key + "_bytes", n.longValue());
                }
            }
        }
        return m;
    }

    @Override
    public String notes(Schema schema) {
        if (schema.ack() != ReplicationAck.NONE) {
            return "3-member replica set; write concern " + switch (schema.ack()) {
                case LEADER -> "w:1";
                case QUORUM -> "w:majority";
                default -> "w:" + cfg.nodeCount();
            } + ", j:true";
        }
        return "single-node replica set; durability = write concern ("
                + switch (schema.durability()) {
                    case SHIPPED -> "default majority";
                    case RELAXED -> "w:1, j:false";
                    case STRICT -> "majority, j:true";
                } + ")";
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
            replicaClient.close();
        }
        if (client != null) {
            client.close();
        }
    }
}
