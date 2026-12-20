package com.dbbench.config;

/**
 * When a write is acknowledged in a replicated cluster (3 nodes). Each database maps this onto its own mechanism
 * (Postgres synchronous_standby_names, Mongo write concern, Cassandra consistency level, Redis WAIT, Raft).
 */
public enum ReplicationAck {
    /** Single node, no replication. */
    NONE,
    /** Ack once the leader / primary has it; replicas catch up asynchronously (a crash can lose acked writes). */
    LEADER,
    /** Ack once a majority of copies (2 of 3) have it: survives losing any one node. */
    QUORUM,
    /** Ack once every copy (3 of 3) has it: slowest node sets the pace, and one node down blocks writes. */
    ALL
}
