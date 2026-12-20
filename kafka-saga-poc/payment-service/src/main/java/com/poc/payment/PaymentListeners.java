package com.poc.payment;

import com.poc.common.MessageType;
import com.poc.common.SagaMessage;
import com.poc.common.SagaMode;
import com.poc.common.Topics;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Same business logic, two triggers (see InventoryListeners for the full explanation). */
@Component
public class PaymentListeners {

    private static final Logger log = LoggerFactory.getLogger(PaymentListeners.class);
    private final PaymentService payments;

    public PaymentListeners(PaymentService payments) {
        this.payments = payments;
    }

    /** ORCHESTRATION: "PROCESS_PAYMENT" command from the orchestrator. Reply on saga.replies. */
    @KafkaListener(topics = Topics.PAYMENT_COMMANDS, groupId = "payment-service")
    public void onCommand(ConsumerRecord<String, SagaMessage> record) {
        SagaMessage cmd = record.value();
        log.info("[CONSUME] {} from {}-{}@{}", cmd, record.topic(), record.partition(), record.offset());
        switch (cmd.type()) {
            case PROCESS_PAYMENT -> payments.process(cmd, Topics.SAGA_REPLIES);
            case CANCEL_PAYMENT -> payments.cancel(cmd, Topics.SAGA_REPLIES);
            default -> log.warn("unexpected command {}", cmd.type());
        }
    }

    /** CHOREOGRAPHY: "stock was reserved" means it's time to charge. Publish on payment.events. */
    @KafkaListener(topics = Topics.INVENTORY_EVENTS, groupId = "payment-choreography")
    public void onInventoryEvent(ConsumerRecord<String, SagaMessage> record) {
        SagaMessage event = record.value();
        if (event.type() != MessageType.INVENTORY_RESERVED) return;   // ignore FAILED / RELEASED
        log.info("[CONSUME] {} from {}-{}@{}", event, record.topic(), record.partition(), record.offset());
        payments.process(event, Topics.PAYMENT_EVENTS);
    }

    /** CHOREOGRAPHY compensation: an order was cancelled (for any reason) -> refund / block the charge. */
    @KafkaListener(topics = Topics.ORDER_EVENTS, groupId = "payment-choreography")
    public void onOrderEvent(ConsumerRecord<String, SagaMessage> record) {
        SagaMessage event = record.value();
        if (event.type() != MessageType.ORDER_CANCELLED || event.mode() != SagaMode.CHOREOGRAPHY) return;
        log.info("[CONSUME] {} from {}-{}@{}", event, record.topic(), record.partition(), record.offset());
        payments.cancel(event, Topics.PAYMENT_EVENTS);
    }
}
