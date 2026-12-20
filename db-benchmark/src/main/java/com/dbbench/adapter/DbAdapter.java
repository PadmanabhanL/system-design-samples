package com.dbbench.adapter;

import com.dbbench.data.DataGenerator;
import java.util.Map;

/** One implementation per database. Uses the native driver directly: no ORM / Spring Data in the measured path. */
public interface DbAdapter extends AutoCloseable {

    String name();

    /** Gives the adapter the record generator, for adapters that must regenerate keys (e.g. Memcached count()). */
    default void bind(DataGenerator gen) {}

    void open() throws Exception;

    String version() throws Exception;

    /**
     * Drop all data, recreate the schema and apply durability settings. Called before every run.
     * Must fail rather than silently run a durability level the database cannot provide.
     */
    void prepare(Schema schema) throws Exception;

    Session newSession() throws Exception;

    /** A read session against one replica (for replication-lag probes). Only cluster setups that expose one. */
    default Session newReplicaSession() throws Exception {
        throw new UnsupportedOperationException(name() + ": no directly readable replica");
    }

    /** Records actually stored (or retrievable), to verify what the run claims it wrote. */
    long count() throws Exception;

    /** DB-reported storage / memory figures in bytes. */
    Map<String, Long> footprint() throws Exception;

    /** How this DB maps the generic schema / durability, so results aren't misread. Goes into the summary. */
    default String notes(Schema schema) {
        return "";
    }

    String container();

    /** Data directory inside the container, or blank if the DB keeps nothing on disk. */
    String dataDir();

    @Override
    void close();
}
