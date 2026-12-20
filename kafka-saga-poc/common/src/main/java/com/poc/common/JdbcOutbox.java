package com.poc.common;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * TRANSACTIONAL OUTBOX: write side + relay.
 *
 *   ┌──────────── one DB transaction ────────────┐
 *   │ UPDATE orders ...    INSERT INTO outbox ... │      relay (every 500 ms)        Kafka
 *   └─────────────────────────────────────────────┘  ─▶ SELECT unsent FOR UPDATE ─▶ send ─▶ mark sent
 *
 * Guarantees:
 *  - No message without the business change, and no business change without its message (atomic).
 *  - The relay is AT-LEAST-ONCE: if it crashes after sending but before marking a row sent, the
 *    row is sent again. Consumers are idempotent (deterministic messageId), so that's harmless.
 *  - Rows go out in id order and the relay stops at the first failure, which keeps per-order ordering.
 *  - FOR UPDATE SKIP LOCKED: two instances of a service never send the same row at the same time.
 *    (With several instances, the global ordering across instances is not strict. Fine for a PoC.)
 *
 * Production alternative: Debezium (CDC) reads the outbox table from the DB's write-ahead log
 * instead of polling.
 */
@Component
@ConditionalOnProperty(name = "poc.outbox.enabled", havingValue = "true")
public class JdbcOutbox implements OutboxWriter {

    private static final Logger log = LoggerFactory.getLogger(JdbcOutbox.class);

    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final MessagePublisher publisher;

    public JdbcOutbox(JdbcTemplate jdbc, JsonMapper json, MessagePublisher publisher) {
        this.jdbc = jdbc;
        this.json = json;
        this.publisher = publisher;
    }

    @PostConstruct
    void createTable() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS outbox (
                    id         BIGSERIAL PRIMARY KEY,
                    topic      VARCHAR NOT NULL,
                    msg_key    VARCHAR NOT NULL,
                    payload    TEXT    NOT NULL,
                    created_at TIMESTAMP NOT NULL DEFAULT now(),
                    sent_at    TIMESTAMP
                )""");
        log.info("[OUTBOX] enabled: messages are written to the outbox table and relayed to Kafka");
    }

    /** Joins the caller's transaction (JdbcTemplate uses the same connection as JPA). */
    @Override
    public void save(String topic, SagaMessage msg) {
        jdbc.update("INSERT INTO outbox(topic, msg_key, payload) VALUES (?, ?, ?)",
                topic, msg.key(), json.writeValueAsString(msg));
        log.info("[OUTBOX] stored {} for {} (relayed after commit)", msg.type(), topic);
    }

    @Scheduled(fixedDelayString = "${poc.outbox.poll-interval-ms:500}")
    @Transactional
    public void relay() {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT id, topic, payload FROM outbox
                WHERE sent_at IS NULL ORDER BY id LIMIT 100
                FOR UPDATE SKIP LOCKED""");
        int sent = 0;
        for (Map<String, Object> row : rows) {
            SagaMessage msg = json.readValue((String) row.get("payload"), SagaMessage.class);
            MDC.put("orderId", msg.key());
            try {
                publisher.sendNow((String) row.get("topic"), msg).get(15, TimeUnit.SECONDS);
                jdbc.update("UPDATE outbox SET sent_at = now() WHERE id = ?", row.get("id"));
                sent++;
            } catch (Exception e) {
                // Kafka is down or slow. Stop here (keep ordering); the rows stay pending and are retried next run.
                Throwable root = e;
                while (root.getCause() != null) root = root.getCause();
                log.warn("[OUTBOX] Kafka unavailable ({}: {}), {} message(s) still pending - will retry",
                        root.getClass().getSimpleName(), root.getMessage(), rows.size() - sent);
                break;
            } finally {
                MDC.remove("orderId");
            }
        }
        if (sent > 0) log.info("[OUTBOX] relayed {} message(s)", sent);
        jdbc.update("DELETE FROM outbox WHERE sent_at < now() - interval '1 hour'");   // housekeeping
    }
}
