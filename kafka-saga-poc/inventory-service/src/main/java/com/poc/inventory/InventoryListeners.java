package com.poc.inventory;

import com.poc.common.SagaMessage;
import com.poc.common.SagaMode;
import com.poc.common.Topics;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * The two ways inventory-service gets triggered. Same business logic, different wiring:
 *
 *  ORCHESTRATION: listen to COMMANDS addressed to us, answer on saga.replies.
 *  CHOREOGRAPHY:  listen to OTHER services' events, publish our own facts on inventory.events.
 *
 * Each listener has its own consumer group (groupId), so each receives every record of its topics.
 */
@Component
public class InventoryListeners {

    private static final Logger log = LoggerFactory.getLogger(InventoryListeners.class);
    private final InventoryService inventoryService;

    public InventoryListeners(InventoryService inventoryService) {
        this.inventoryService = inventoryService;
    }

    // ---------------- Orchestration ----------------
    @KafkaListener(topics = Topics.INVENTORY_COMMANDS, groupId = "inventory-service")
    public void onCommand(ConsumerRecord<String, SagaMessage> record) {
        SagaMessage cmd = record.value();
        log.info("[CONSUME] {} from {}-{}@{}", cmd, record.topic(), record.partition(), record.offset());
        switch (cmd.type()) {
            case RESERVE_INVENTORY -> inventoryService.reserve(cmd, Topics.SAGA_REPLIES);
            case RELEASE_INVENTORY -> inventoryService.release(cmd, Topics.SAGA_REPLIES);
            default -> log.warn("unexpected command {}", cmd.type());
        }
    }

    // ---------------- Choreography ----------------
    @KafkaListener(topics = Topics.ORDER_EVENTS, groupId = "inventory-choreography")
    public void onEvent(ConsumerRecord<String, SagaMessage> record) {
        SagaMessage event = record.value();
        // order.events also carries ORDER_CANCELLED of ORCHESTRATED sagas. Those are compensated by the
        // orchestrator's commands, so a choreography participant must stay out of them.
        if (event.mode() != SagaMode.CHOREOGRAPHY) return;
        switch (event.type()) {
            case ORDER_CREATED -> {
                log.info("[CONSUME] {} from {}-{}@{}", event, record.topic(), record.partition(), record.offset());
                inventoryService.reserve(event, Topics.INVENTORY_EVENTS);
            }
            case ORDER_CANCELLED -> {
                // Whatever the reason (out of stock, payment failed, timeout): give the stock back.
                log.info("[CONSUME] {} from {}-{}@{} -> compensating on our own",
                        event, record.topic(), record.partition(), record.offset());
                inventoryService.release(event, Topics.INVENTORY_EVENTS);
            }
            default -> log.debug("not interested in {}", event.type());   // e.g. ORDER_CONFIRMED
        }
    }
}
