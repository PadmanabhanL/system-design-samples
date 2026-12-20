package com.dbbench.adapter;

import com.dbbench.config.Durability;
import com.dbbench.config.ReplicationAck;

/** What each adapter must set up before a run. Every DB maps this onto its own native concepts. */
public record Schema(int secondaryIndexes, Durability durability, ReplicationAck ack) {

    public static final int MAX_SECONDARY_INDEXES = 3;

    public Schema {
        if (secondaryIndexes < 0 || secondaryIndexes > MAX_SECONDARY_INDEXES) {
            throw new IllegalArgumentException("secondaryIndexes must be 0.." + MAX_SECONDARY_INDEXES);
        }
    }
}
