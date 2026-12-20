package com.dbbench.adapter.dynamodb;

import com.dbbench.adapter.DbAdapter;
import com.dbbench.adapter.Replication;
import com.dbbench.adapter.Schema;
import com.dbbench.adapter.Session;
import com.dbbench.config.BenchProperties;
import com.dbbench.model.Rec;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.apache.ApacheHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.BatchWriteItemResponse;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.GlobalSecondaryIndex;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.Projection;
import software.amazon.awssdk.services.dynamodb.model.ProjectionType;
import software.amazon.awssdk.services.dynamodb.model.PutRequest;
import software.amazon.awssdk.services.dynamodb.model.ResourceNotFoundException;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;
import software.amazon.awssdk.services.dynamodb.model.Select;
import software.amazon.awssdk.services.dynamodb.model.TableDescription;
import software.amazon.awssdk.services.dynamodb.model.WriteRequest;

/**
 * DynamoDB Local: an emulator (Java on top of SQLite), so its TIMINGS ARE NOT MEANINGFUL.
 * It is here to learn the API's shape and limits: key design, GSIs, 25-item BatchWriteItem,
 * unprocessed items that the client must retry, 400 KB item limit.
 */
public final class DynamoDbAdapter implements DbAdapter {

    private static final String TABLE = "records";
    private static final int MAX_BATCH_WRITE = 25; // hard API limit
    private static final int MAX_UNPROCESSED_RETRIES = 10;

    private final BenchProperties.Endpoint cfg;
    private DynamoDbClient ddb;

    public DynamoDbAdapter(BenchProperties.Endpoint cfg) {
        this.cfg = cfg;
    }

    @Override
    public String name() {
        return "dynamodb";
    }

    @Override
    public void open() {
        ddb = DynamoDbClient.builder()
                .endpointOverride(URI.create(cfg.url()))
                .region(Region.US_EAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("local", "local")))
                .httpClientBuilder(ApacheHttpClient.builder().maxConnections(128))
                .build();
        ddb.listTables();
    }

    @Override
    public String version() {
        return "local";
    }

    @Override
    public void prepare(Schema schema) {
        Replication.check(cfg, schema.ack());
        try (var waiter = ddb.waiter()) {
            try {
                ddb.deleteTable(b -> b.tableName(TABLE));
                waiter.waitUntilTableNotExists(b -> b.tableName(TABLE));
            } catch (ResourceNotFoundException e) {
                // first run
            }
            var attrs = new ArrayList<AttributeDefinition>();
            attrs.add(attr("id", ScalarAttributeType.S));
            var gsis = new ArrayList<GlobalSecondaryIndex>();
            int idx = schema.secondaryIndexes();
            if (idx >= 1) {
                attrs.add(attr("userId", ScalarAttributeType.N));
                attrs.add(attr("ts", ScalarAttributeType.N));
                gsis.add(gsi("by_user_ts", "userId", "ts"));
            }
            if (idx >= 2) {
                attrs.add(attr("category", ScalarAttributeType.S));
                gsis.add(gsi("by_category", "category", null));
            }
            if (idx >= 3) {
                attrs.add(attr("amount", ScalarAttributeType.N));
                gsis.add(gsi("by_category_amount", "category", "amount"));
            }
            ddb.createTable(b -> {
                b.tableName(TABLE)
                        .billingMode(BillingMode.PAY_PER_REQUEST)
                        .attributeDefinitions(attrs)
                        .keySchema(KeySchemaElement.builder().attributeName("id").keyType(KeyType.HASH).build());
                if (!gsis.isEmpty()) {
                    b.globalSecondaryIndexes(gsis);
                }
            });
            waiter.waitUntilTableExists(b -> b.tableName(TABLE));
        }
    }

    private static AttributeDefinition attr(String name, ScalarAttributeType type) {
        return AttributeDefinition.builder().attributeName(name).attributeType(type).build();
    }

    private static GlobalSecondaryIndex gsi(String name, String hash, String range) {
        var keys = new ArrayList<KeySchemaElement>();
        keys.add(KeySchemaElement.builder().attributeName(hash).keyType(KeyType.HASH).build());
        if (range != null) {
            keys.add(KeySchemaElement.builder().attributeName(range).keyType(KeyType.RANGE).build());
        }
        return GlobalSecondaryIndex.builder().indexName(name).keySchema(keys)
                .projection(Projection.builder().projectionType(ProjectionType.ALL).build()).build();
    }

    @Override
    public Session newSession() {
        return new Session() {
            @Override
            public void insert(Rec r) {
                ddb.putItem(b -> b.tableName(TABLE).item(toItem(r)));
            }

            /** BatchWriteItem takes at most 25 items, and may hand back some as "unprocessed" for the caller to retry. */
            @Override
            public void insertBatch(List<Rec> batch) throws InterruptedException {
                for (int from = 0; from < batch.size(); from += MAX_BATCH_WRITE) {
                    var requests = new ArrayList<WriteRequest>(MAX_BATCH_WRITE);
                    for (Rec r : batch.subList(from, Math.min(from + MAX_BATCH_WRITE, batch.size()))) {
                        requests.add(WriteRequest.builder().putRequest(PutRequest.builder().item(toItem(r)).build()).build());
                    }
                    Map<String, List<WriteRequest>> pending = Map.of(TABLE, requests);
                    for (int attempt = 0; !pending.isEmpty(); attempt++) {
                        if (attempt > MAX_UNPROCESSED_RETRIES) {
                            throw new IllegalStateException("unprocessed items after " + MAX_UNPROCESSED_RETRIES + " retries");
                        }
                        if (attempt > 0) {
                            Thread.sleep(10L * attempt);
                        }
                        Map<String, List<WriteRequest>> toSend = pending;
                        BatchWriteItemResponse resp = ddb.batchWriteItem(b -> b.requestItems(toSend));
                        pending = resp.hasUnprocessedItems() ? resp.unprocessedItems() : Map.of();
                    }
                }
            }

            @Override
            public Rec get(String id) {
                var item = ddb.getItem(b -> b.tableName(TABLE).key(Map.of("id", AttributeValue.fromS(id)))).item();
                if (item == null || item.isEmpty()) {
                    return null;
                }
                return new Rec(id, Integer.parseInt(item.get("userId").n()), Long.parseLong(item.get("ts").n()),
                        item.get("category").s(), Long.parseLong(item.get("amount").n()), item.get("payload").s());
            }

            @Override
            public void close() {
                // client is shared and thread-safe
            }
        };
    }

    private static Map<String, AttributeValue> toItem(Rec r) {
        return Map.of(
                "id", AttributeValue.fromS(r.id()),
                "userId", AttributeValue.fromN(Integer.toString(r.userId())),
                "ts", AttributeValue.fromN(Long.toString(r.ts())),
                "category", AttributeValue.fromS(r.category()),
                "amount", AttributeValue.fromN(Long.toString(r.amount())),
                "payload", AttributeValue.fromS(r.payload()));
    }

    @Override
    public long count() {
        long n = 0;
        for (var page : ddb.scanPaginator(b -> b.tableName(TABLE).select(Select.COUNT))) {
            n += page.count();
        }
        return n;
    }

    @Override
    public Map<String, Long> footprint() {
        TableDescription t = ddb.describeTable(b -> b.tableName(TABLE)).table();
        var m = new LinkedHashMap<String, Long>();
        m.put("table_size_bytes", t.tableSizeBytes());
        m.put("item_count", t.itemCount());
        return m;
    }

    @Override
    public String notes(Schema schema) {
        return "EMULATOR (SQLite-backed): timings not meaningful; durability n/a; indexes = GSIs; batches split into 25-item calls";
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
        if (ddb != null) {
            ddb.close();
        }
    }
}
