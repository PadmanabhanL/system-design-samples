package com.poc.common;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * ONE flat message shape for every command/event in the system. Deliberately simple:
 * in a real system each event would have its own schema (Avro/Protobuf + schema registry).
 *
 * messageId is DETERMINISTIC: "{orderId}:{type}". The same logical message therefore always has
 * the same id, even if it is sent twice (retry, redelivery, replay). That is what makes
 * idempotent consumers possible: "have I already processed messageId X?".
 *
 * The Kafka record KEY is always the orderId -> all messages of one order land on the same
 * partition -> they are consumed in order.
 */
public record SagaMessage(
        String messageId,
        MessageType type,
        SagaMode mode,
        Long orderId,
        String customerId,
        String productId,
        int quantity,
        BigDecimal amount,
        String reason,
        Instant createdAt) {

    public static SagaMessage of(MessageType type, SagaMode mode, Long orderId, String customerId,
                                 String productId, int quantity, BigDecimal amount, String reason) {
        return new SagaMessage(orderId + ":" + type, type, mode, orderId, customerId, productId,
                quantity, amount, reason, Instant.now());
    }

    /** Same order details, different message type. Handy for "reply to this command". */
    public SagaMessage next(MessageType nextType, String reason) {
        return of(nextType, mode, orderId, customerId, productId, quantity, amount, reason);
    }

    public String key() {
        return String.valueOf(orderId);
    }

    @Override
    public String toString() {
        return "%s[order=%d, mode=%s, customer=%s, product=%s, qty=%d, amount=%s%s]".formatted(
                type, orderId, mode, customerId, productId, quantity, amount,
                reason == null ? "" : ", reason=" + reason);
    }
}
