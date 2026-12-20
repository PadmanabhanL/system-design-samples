package com.dbbench.adapter;

import com.dbbench.config.BenchProperties;
import com.dbbench.config.ReplicationAck;

public final class Replication {

    private Replication() {}

    /** Every adapter calls this first, so a run is never labelled with a replication level it didn't have. */
    public static void check(BenchProperties.Endpoint endpoint, ReplicationAck ack) {
        if (endpoint.replicated() && ack == ReplicationAck.NONE) {
            throw new UnsupportedOperationException(
                    "replicated cluster: set bench.replication-acks to leader, quorum and/or all");
        }
        if (!endpoint.replicated() && ack != ReplicationAck.NONE) {
            throw new UnsupportedOperationException("single node: replication-ack " + ack + " needs a -repl cluster");
        }
    }
}
