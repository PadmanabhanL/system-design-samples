package com.poc.notification;

import com.poc.common.MessageType;
import com.poc.common.SagaMessage;
import com.poc.common.Topics;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * CONSUMER GROUPS in action. Both listeners read the SAME topic (order.events):
 *
 *   - DIFFERENT groups (notification-email, notification-sms) => each group gets EVERY message
 *     (publish/subscribe: one event, many independent consumers).
 *   - WITHIN a group, each partition is owned by exactly ONE consumer (thread / instance)
 *     (queue semantics: the work is shared out, never duplicated).
 *
 * order.events has 3 partitions:
 *   - email: concurrency=1 => one thread owns all 3 partitions.
 *       Start a 2nd instance (--server.port=8094) and watch the rebalance: the partitions are split 2+1.
 *   - sms:   concurrency=3 => 3 threads, one partition each (see the thread names in the logs).
 *       A 2nd instance adds 3 more consumers, but there are only 3 partitions, so 3 consumers sit idle.
 *       Partitions = the maximum parallelism of a consumer group.
 *
 * Retries + DLQ come from KafkaErrorHandlingConfig (common module): just throw.
 */
@Component
public class NotificationListeners {

    private static final Logger log = LoggerFactory.getLogger(NotificationListeners.class);
    private final IdempotencyStore idempotency;
    private final FakeNotificationProvider provider;

    public NotificationListeners(IdempotencyStore idempotency, FakeNotificationProvider provider) {
        this.idempotency = idempotency;
        this.provider = provider;
    }

    @KafkaListener(id = "email", topics = Topics.ORDER_EVENTS, groupId = "notification-email", concurrency = "1")
    public void email(ConsumerRecord<String, SagaMessage> record) {
        handle("notification-email", "email", record);
    }

    @KafkaListener(id = "sms", topics = Topics.ORDER_EVENTS, groupId = "notification-sms", concurrency = "3")
    public void sms(ConsumerRecord<String, SagaMessage> record) {
        handle("notification-sms", "sms", record);
    }

    private void handle(String group, String channel, ConsumerRecord<String, SagaMessage> record) {
        SagaMessage event = record.value();
        if (event.type() != MessageType.ORDER_CONFIRMED && event.type() != MessageType.ORDER_CANCELLED) return;

        log.info("[CONSUME:{}] {} from {}-{}@{} on thread {}", group, event, record.topic(), record.partition(),
                record.offset(), Thread.currentThread().getName());

        if (idempotency.alreadyProcessed(group, event.messageId())) {
            log.warn("[IDEMPOTENCY:{}] messageId={} already handled -> DUPLICATE SKIPPED (no 2nd {})",
                    group, event.messageId(), channel);
            return;
        }

        String text = event.type() == MessageType.ORDER_CONFIRMED
                ? "Your order #" + event.orderId() + " is confirmed."
                : "Sorry, order #" + event.orderId() + " was cancelled: " + event.reason();
        provider.send(channel, event.messageId(), event.customerId(), text);   // may throw => retry / DLQ

        idempotency.markProcessed(group, event.messageId());                   // only after success
    }
}
