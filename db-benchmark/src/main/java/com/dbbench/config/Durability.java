package com.dbbench.config;

/**
 * Write-durability level applied to every database before a run.
 * Durability is the single biggest factor in write throughput, so it is always made explicit.
 */
public enum Durability {
    /** Whatever the database does out of the box (Postgres: fsync per commit; Redis: periodic RDB snapshots, no AOF). */
    SHIPPED,
    /** Acknowledge before fsync; flush roughly every second (Postgres: synchronous_commit=off; Redis: AOF everysec). */
    RELAXED,
    /** fsync before acknowledging every write (Postgres: synchronous_commit=on; Redis: AOF always). */
    STRICT
}
