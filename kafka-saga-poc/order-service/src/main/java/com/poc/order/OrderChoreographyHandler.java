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

import java.util.Set;

import static com.poc.common.MessageType.*;

/**
 * SAGA CHOREOGRAPHY: there is no "brain". Each service listens for events and decides on its own what to do.
 *
 *   order.events     ORDER_CREATED      ─▶ inventory reserves stock
 *   inventory.events INVENTORY_RESERVED ─▶ payment charges   (order-service only tracks it)
 *   payment.events   PAYMENT_COMPLETED  ─▶ order confirms
 *
 *   Failures:
 *   inventory.events INVENTORY_FAILED   ─▶ order cancels
 *   payment.events   PAYMENT_FAILED     ─▶ order cancels
 *   order.events     ORDER_CANCELLED    ─▶ inventory releases stock, payment refunds/blocks the charge
 *                    (one compensation trigger for EVERY reason: out of stock, payment failed, timeout)
 *
 * Things to notice compared to orchestration:
 * - To understand the flow you have to read ALL services' listeners. Nobody owns the big picture.
 * - Adding a step means changing who listens to what, possibly in several services.
 * - Events from DIFFERENT topics are NOT ordered relative to each other. PAYMENT_COMPLETED (payment.events)
 *   can be consumed before INVENTORY_RESERVED (inventory.events), so the handlers below accept a
 *   payment result from PENDING as well as from INVENTORY_RESERVED.
 */
@Component
public class OrderChoreographyHandler {

    private static final Logger log = LoggerFactory.getLogger(OrderChoreographyHandler.class);

    private final OrderRepository orders;
    private final MessagePublisher publisher;
    private final SagaTimeline timeline;

    public OrderChoreographyHandler(OrderRepository orders, MessagePublisher publisher, SagaTimeline timeline) {
        this.orders = orders;
        this.publisher = publisher;
        this.timeline = timeline;
    }

    /** Just announce the fact. Whoever cares (inventory) will react. */
    public void start(Order order) {
        publisher.publish(Topics.ORDER_EVENTS, order.toMessage(ORDER_CREATED, null));
        timeline.record(order, "published ORDER_CREATED (no one is told what to do)");
    }

    @KafkaListener(topics = {Topics.INVENTORY_EVENTS, Topics.PAYMENT_EVENTS}, groupId = "order-choreography")
    @Transactional
    public void onEvent(ConsumerRecord<String, SagaMessage> record) {
        SagaMessage event = record.value();
        log.info("[CONSUME] {} from {}-{}@{}", event, record.topic(), record.partition(), record.offset());

        Order order = orders.findById(event.orderId()).orElse(null);
        if (order == null) {
            log.warn("[SAGA-CHOREO] unknown order {} - ignoring", event.orderId());
            return;
        }

        switch (event.type()) {
            case INVENTORY_RESERVED -> {
                if (!expect(order, Set.of(OrderStatus.PENDING), event)) return;
                order.moveTo(OrderStatus.INVENTORY_RESERVED, null);
                timeline.record(order, "saw INVENTORY_RESERVED (payment-service reacts to it, not us)");
            }
            case INVENTORY_FAILED -> {
                if (!expect(order, Set.of(OrderStatus.PENDING), event)) return;
                cancel(order, event.reason(), "saw INVENTORY_FAILED");
            }
            case PAYMENT_COMPLETED -> {
                if (!expect(order, Set.of(OrderStatus.PENDING, OrderStatus.INVENTORY_RESERVED), event)) return;
                order.moveTo(OrderStatus.CONFIRMED, null);
                publisher.publish(Topics.ORDER_EVENTS, order.toMessage(ORDER_CONFIRMED, null));
                timeline.record(order, "saw PAYMENT_COMPLETED, order CONFIRMED, published ORDER_CONFIRMED");
            }
            case PAYMENT_FAILED -> {
                if (!expect(order, Set.of(OrderStatus.PENDING, OrderStatus.INVENTORY_RESERVED), event)) return;
                // We do NOT tell inventory to release. Our ORDER_CANCELLED event is enough: inventory
                // (and payment) react to it on their own.
                cancel(order, event.reason(), "saw PAYMENT_FAILED");
            }
            case INVENTORY_RELEASED -> timeline.record(order, "saw INVENTORY_RELEASED (" + event.reason() + ")");
            case PAYMENT_CANCELLED -> timeline.record(order, "saw PAYMENT_CANCELLED (" + event.reason() + ")");
            default -> log.debug("[SAGA-CHOREO] not interested in {}", event.type());
        }
    }

    /**
     * SAGA TIMEOUT (called by SagaTimeoutWatcher). Nobody orchestrates, so we just announce
     * ORDER_CANCELLED. Inventory releases whatever it reserved; payment refunds or blocks the
     * charge. Each service compensates ITSELF.
     */
    @Transactional
    public void timeout(Long orderId, String waitedFor) {
        Order order = orders.findById(orderId).orElseThrow();
        if (order.getStatus() != OrderStatus.PENDING && order.getStatus() != OrderStatus.INVENTORY_RESERVED) return;
        cancel(order, "saga timed out waiting for " + waitedFor, "TIMEOUT");
    }

    private void cancel(Order order, String reason, String step) {
        order.moveTo(OrderStatus.CANCELLED, reason);
        publisher.publish(Topics.ORDER_EVENTS, order.toMessage(ORDER_CANCELLED, reason));
        timeline.record(order, step + ", order CANCELLED (" + reason + "), published ORDER_CANCELLED");
    }

    private boolean expect(Order order, Set<OrderStatus> allowed, SagaMessage event) {
        if (allowed.contains(order.getStatus())) return true;
        log.warn("[SAGA-CHOREO] order={} is {}; {} only applies in {} -> duplicate/late event, IGNORED",
                order.getId(), order.getStatus(), event.type(), allowed);
        return false;
    }
}
