package com.dbbench.config;

import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("bench")
public record BenchProperties(
        String db,
        String workload,
        long records,
        List<Integer> threads,
        List<Integer> batchSizes,
        Durability durability,
        List<ReplicationAck> replicationAcks,
        int secondaryIndexes,
        List<KeyOrder> keyOrders,
        int settleSeconds,
        int readSeconds,
        int payloadBytes,
        int users,
        long seed,
        long warmupRecords,
        int maxSeconds,
        long maxErrors,
        String resultsDir,
        boolean dockerStats,
        Map<String, Endpoint> dbs) {

    /**
     * How to reach one database and its container(s). user/password/dataDir/replicaUrl are optional.
     * For clusters, container is a comma-separated list (memory and disk are summed over all nodes)
     * and replicaUrl points at one replica for replication-lag probes.
     */
    public record Endpoint(String url, String user, String password, String container, String dataDir,
                           String replicaUrl, Integer nodes) {

        public int nodeCount() {
            return nodes == null ? 1 : nodes;
        }

        public boolean replicated() {
            return nodeCount() > 1;
        }
    }

    public List<ReplicationAck> acks() {
        return replicationAcks == null || replicationAcks.isEmpty() ? List.of(ReplicationAck.NONE) : replicationAcks;
    }

    public List<KeyOrder> orders() {
        return keyOrders == null || keyOrders.isEmpty() ? List.of(KeyOrder.SEQUENTIAL) : keyOrders;
    }

    public Endpoint endpoint(String name) {
        Endpoint e = dbs == null ? null : dbs.get(name);
        if (e == null) {
            throw new IllegalArgumentException("No bench.dbs." + name + " entry in application.yml");
        }
        return e;
    }
}
