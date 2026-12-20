package com.poc.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.concurrent.CompletableFuture;

/**
 * PRODUCER used by every saga service. The key is always the orderId: same order =>
 * same partition => processed in order.
 *
 * Two ways to publish, chosen by `poc.outbox.enabled`:
 *
 *  OUTBOX ON (order/inventory/payment services):
 *    publish() only INSERTs the message into the `outbox` table, inside the caller's DB transaction.
 *    The business change and the message commit or roll back TOGETHER. A background relay
 *    (JdbcOutbox) sends it to Kafka afterwards. Kafka down? Orders still succeed; the messages wait.
 *
 *  OUTBOX OFF (the simple version):
 *    send to Kafka right after the DB transaction commits. Gap: a crash between commit and send
 *    loses the message ("dual write problem"), and if Kafka is down the send fails.
 */
@Component
public class MessagePublisher {

    private static final Logger log = LoggerFactory.getLogger(MessagePublisher.class);
    private final KafkaTemplate<String, SagaMessage> kafka;
    private final ObjectProvider<OutboxWriter> outbox;

    public MessagePublisher(KafkaTemplate<String, SagaMessage> kafka, ObjectProvider<OutboxWriter> outbox) {
        this.kafka = kafka;
        this.outbox = outbox;
    }

    public void publish(String topic, SagaMessage msg) {
        OutboxWriter writer = outbox.getIfAvailable();
        if (writer != null) {
            writer.save(topic, msg);
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    sendNow(topic, msg);
                }
            });
        } else {
            sendNow(topic, msg);
        }
    }

    /** Send immediately, bypassing the outbox (the outbox relay uses this). */
    public CompletableFuture<SendResult<String, SagaMessage>> sendNow(String topic, SagaMessage msg) {
        return kafka.send(topic, msg.key(), msg).whenComplete((result, ex) -> {
            if (ex != null) {
                log.error("[PRODUCE] FAILED {} -> {}: {}", msg.type(), topic, ex.getMessage());
            } else {
                var md = result.getRecordMetadata();
                log.info("[PRODUCE] {} -> {} (partition={}, offset={}, key={})",
                        msg, topic, md.partition(), md.offset(), msg.key());
            }
        });
    }
}
