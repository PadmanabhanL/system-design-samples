package com.poc.common;

/**
 * Where MessagePublisher stores a message when the TRANSACTIONAL OUTBOX is enabled
 * (poc.outbox.enabled=true). Kept as a tiny interface so that MessagePublisher has no
 * compile-time link to JDBC (notification-service has no database).
 */
public interface OutboxWriter {
    void save(String topic, SagaMessage msg);
}
