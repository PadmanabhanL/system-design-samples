package com.poc.order;

import com.poc.common.MessageType;
import com.poc.common.MessagePublisher;
import com.poc.common.SagaMessage;
import com.poc.common.Topics;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Tools for experiments. Re-sends a message for an existing order (same deterministic messageId)
 * N times, to watch idempotent consumers drop the duplicates:
 *
 *   POST /debug/orders/1/resend/ORDER_CONFIRMED?times=3    -> notification-service: Redis de-dup
 *   POST /debug/orders/1/resend/RESERVE_INVENTORY?times=2  -> inventory-service: processed_messages table
 *   POST /debug/orders/1/resend/PROCESS_PAYMENT?times=2    -> payment-service: unique payment per order
 */
@RestController
@RequestMapping("/debug")
public class DebugController {

    private final OrderRepository orders;
    private final MessagePublisher publisher;

    public DebugController(OrderRepository orders, MessagePublisher publisher) {
        this.orders = orders;
        this.publisher = publisher;
    }

    @PostMapping("/orders/{id}/resend/{type}")
    public ResponseEntity<?> resend(@PathVariable Long id, @PathVariable MessageType type,
                                    @RequestParam(defaultValue = "2") int times) {
        Order order = orders.findById(id).orElse(null);
        if (order == null) return ResponseEntity.notFound().build();

        String topic = switch (type) {
            case RESERVE_INVENTORY, RELEASE_INVENTORY -> Topics.INVENTORY_COMMANDS;
            case PROCESS_PAYMENT -> Topics.PAYMENT_COMMANDS;
            case ORDER_CREATED, ORDER_CONFIRMED, ORDER_CANCELLED -> Topics.ORDER_EVENTS;
            default -> null;
        };
        if (topic == null) return ResponseEntity.badRequest().body("type not supported for resend: " + type);

        SagaMessage msg = order.toMessage(type, order.getFailureReason());
        for (int i = 0; i < times; i++) publisher.publish(topic, msg);
        return ResponseEntity.ok(Map.of("sent", times, "topic", topic, "messageId", msg.messageId()));
    }
}
