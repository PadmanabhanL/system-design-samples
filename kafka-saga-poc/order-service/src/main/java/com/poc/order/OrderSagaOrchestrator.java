package com.poc.order;

import com.poc.common.MessagePublisher;
import com.poc.common.SagaMessage;
import com.poc.common.Topics;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import static com.poc.common.MessageType.*;

/**
 * SAGA ORCHESTRATION: the orchestrator is the "brain".
 *
 *   Order ──RESERVE_INVENTORY──▶ Inventory ──INVENTORY_RESERVED──▶ Order
 *   Order ──PROCESS_PAYMENT────▶ Payment   ──PAYMENT_COMPLETED───▶ Order ──▶ CONFIRMED
 *
 *   Failure + compensation:
 *   Payment ──PAYMENT_FAILED──▶ Order ──RELEASE_INVENTORY──▶ Inventory ──INVENTORY_RELEASED──▶ Order ──▶ CANCELLED
 *
 * - Participants (inventory, payment) know NOTHING about the overall flow. They execute a command
 *   and reply on saga.replies.
 * - The whole flow is readable in one place: this class. That's the main selling point of orchestration.
 * - The order's status IS the saga state. Each reply is only accepted in the expected state, so
 *   duplicates and out-of-order replies are safely ignored (idempotency through the state machine).
 */
@Component
public class OrderSagaOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(OrderSagaOrchestrator.class);

    private final OrderRepository orders;
    private final MessagePublisher publisher;
    private final SagaTimeline timeline;

    public OrderSagaOrchestrator(OrderRepository orders, MessagePublisher publisher, SagaTimeline timeline) {
        this.orders = orders;
        this.publisher = publisher;
        this.timeline = timeline;
    }

    /** Step 1: called right after the order is saved. */
    public void start(Order order) {
        publisher.publish(Topics.INVENTORY_COMMANDS, order.toMessage(RESERVE_INVENTORY, null));
        timeline.record(order, "STEP 1 -> sent RESERVE_INVENTORY to inventory-service");
    }

    @KafkaListener(topics = Topics.SAGA_REPLIES, groupId = "order-orchestrator")
    @Transactional
    public void onReply(ConsumerRecord<String, SagaMessage> record) {
        SagaMessage reply = record.value();
        log.info("[CONSUME] {} from {}-{}@{}", reply, record.topic(), record.partition(), record.offset());

        Order order = orders.findById(reply.orderId()).orElse(null);
        if (order == null) {
            log.warn("[SAGA-ORCH] unknown order {} - ignoring", reply.orderId());
            return;
        }

        switch (reply.type()) {
            case INVENTORY_RESERVED -> {
                if (!expect(order, OrderStatus.PENDING, reply)) return;
                order.moveTo(OrderStatus.PAYMENT_PENDING, null);
                publisher.publish(Topics.PAYMENT_COMMANDS, order.toMessage(PROCESS_PAYMENT, null));
                timeline.record(order, "STEP 2 <- INVENTORY_RESERVED, sent PROCESS_PAYMENT to payment-service");
            }
            case INVENTORY_FAILED -> {
                if (!expect(order, OrderStatus.PENDING, reply)) return;
                // Nothing was reserved, so there is nothing to compensate. Just cancel.
                cancel(order, reply.reason(), "<- INVENTORY_FAILED, nothing to compensate");
            }
            case PAYMENT_COMPLETED -> {
                if (!expect(order, OrderStatus.PAYMENT_PENDING, reply)) return;
                order.moveTo(OrderStatus.CONFIRMED, null);
                publisher.publish(Topics.ORDER_EVENTS, order.toMessage(ORDER_CONFIRMED, null));
                timeline.record(order, "STEP 3 <- PAYMENT_COMPLETED, order CONFIRMED (saga done)");
            }
            case PAYMENT_FAILED -> {
                if (!expect(order, OrderStatus.PAYMENT_PENDING, reply)) return;
                // COMPENSATION: undo step 1 (the reservation) before cancelling.
                order.moveTo(OrderStatus.COMPENSATING, reply.reason());
                publisher.publish(Topics.INVENTORY_COMMANDS, order.toMessage(RELEASE_INVENTORY, reply.reason()));
                timeline.record(order, "COMPENSATE <- PAYMENT_FAILED (" + reply.reason() + "), sent RELEASE_INVENTORY");
            }
            case INVENTORY_RELEASED -> {
                if (!expect(order, OrderStatus.COMPENSATING, reply)) return;
                cancel(order, order.getFailureReason(), "<- INVENTORY_RELEASED, compensation finished");
            }
            case PAYMENT_CANCELLED -> timeline.record(order, "<- PAYMENT_CANCELLED (" + reply.reason() + ")");
            default -> log.warn("[SAGA-ORCH] unexpected reply type {}", reply.type());
        }
    }

    /**
     * SAGA TIMEOUT (called by SagaTimeoutWatcher). A reply never came: a participant is down, or
     * its message ended up in a DLT. We can't know how far the saga got, so we compensate EVERY
     * step that might have happened. Both compensations are safe even if the step never ran:
     *   RELEASE_INVENTORY: releases the reservation if there is one, otherwise leaves a
     *                      "released" tombstone so a late RESERVE is refused
     *   CANCEL_PAYMENT:    refunds if charged, otherwise leaves a "cancelled" tombstone so a
     *                      late PROCESS_PAYMENT does not charge
     * Commands for one order share a partition (key = orderId), so a RESERVE/PROCESS still
     * waiting in Kafka is processed BEFORE its compensation, never after.
     * The saga ends when INVENTORY_RELEASED arrives (the same path as a payment failure).
     */
    @Transactional
    public void timeout(Long orderId, String waitedFor) {
        Order order = orders.findById(orderId).orElseThrow();
        if (order.getStatus() != OrderStatus.PENDING && order.getStatus() != OrderStatus.PAYMENT_PENDING) return;
        String reason = "saga timed out waiting for " + waitedFor;
        order.moveTo(OrderStatus.COMPENSATING, reason);
        publisher.publish(Topics.INVENTORY_COMMANDS, order.toMessage(RELEASE_INVENTORY, reason));
        publisher.publish(Topics.PAYMENT_COMMANDS, order.toMessage(CANCEL_PAYMENT, reason));
        timeline.record(order, "TIMEOUT (" + reason + "), sent RELEASE_INVENTORY + CANCEL_PAYMENT");
    }

    private void cancel(Order order, String reason, String step) {
        order.moveTo(OrderStatus.CANCELLED, reason);
        publisher.publish(Topics.ORDER_EVENTS, order.toMessage(ORDER_CANCELLED, reason));
        timeline.record(order, step + ", order CANCELLED (" + reason + ")");
    }

    private boolean expect(Order order, OrderStatus expected, SagaMessage reply) {
        if (order.getStatus() == expected) return true;
        log.warn("[SAGA-ORCH] order={} is {} but {} expects {} -> duplicate/late reply, IGNORED",
                order.getId(), order.getStatus(), reply.type(), expected);
        return false;
    }
}
