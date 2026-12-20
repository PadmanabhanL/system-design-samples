package com.poc.lab;

import org.apache.kafka.clients.producer.Partitioner;
import org.apache.kafka.common.Cluster;
import org.apache.kafka.common.utils.Utils;

import java.util.Map;

/**
 * CUSTOM PARTITIONER. The default partitioner does: partition = murmur2(key) % numPartitions,
 * so the same key always lands on the same partition (and per-key ordering is guaranteed).
 *
 * This one gives "VIP-*" keys partition 0 to themselves (think: a dedicated, never-backlogged lane)
 * and hashes every other key over partitions 1..n-1.
 *
 * Warning: changing the partition count (or the partitioner) changes where keys go. Ordering is
 * only guaranteed for records that end up on the same partition.
 */
public class VipPartitioner implements Partitioner {

    @Override
    public int partition(String topic, Object key, byte[] keyBytes, Object value, byte[] valueBytes, Cluster cluster) {
        int partitions = cluster.partitionCountForTopic(topic);
        if (keyBytes == null || partitions == 1) return 0;
        if (key.toString().startsWith("VIP")) return 0;
        return 1 + Utils.toPositive(Utils.murmur2(keyBytes)) % (partitions - 1);
    }

    @Override public void close() {}
    @Override public void configure(Map<String, ?> configs) {}
}
