package com.dbbench.adapter;

import com.dbbench.model.Rec;
import java.util.List;

/**
 * One per worker thread, like a connection borrowed from a pool for the duration of the run.
 * Later phases add rangeScan / update / delete here.
 */
public interface Session extends AutoCloseable {

    /** One record, one round trip, acknowledged at the configured durability. */
    void insert(Rec r) throws Exception;

    /** Many records in one round trip (JDBC batch in one transaction, Redis pipeline, ...). */
    void insertBatch(List<Rec> batch) throws Exception;

    /** Point read by primary key; null if absent. Used for replica-lag probes now, point-read tests later. */
    default Rec get(String id) throws Exception {
        throw new UnsupportedOperationException("get not implemented");
    }

    @Override
    void close() throws Exception;
}
