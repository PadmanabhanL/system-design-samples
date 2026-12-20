package com.poc.lab;

import com.poc.lab.FailureSimulator.LabMessage;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * DELIVERY GUARANTEES, side by side.
 *
 * Every listener below is its OWN consumer group (listener id = group id), so each one receives
 * EVERY message on lab.events. Send some messages, then compare the results at GET /lab/stats.
 *
 * The difference between the guarantees is simply WHEN the offset is committed relative to the
 * work (the "side effect"):
 *
 *   AT-MOST-ONCE   commit -> work          crash in between => message LOST, never duplicated
 *   AT-LEAST-ONCE  work   -> commit        crash in between => message REDELIVERED, work DUPLICATED
 *   IDEMPOTENT     at-least-once + "have I seen this id?" check in the SAME DB transaction as the work
 *                  => "effectively once" for DB side effects (the most common real-world answer)
 *   EXACTLY-ONCE   Kafka transaction: (produce output + commit input offset) atomically
 *                  => true exactly-once, but ONLY for Kafka -> Kafka pipelines
 */
@Component
public class LabConsumers {

    private static final Logger log = LoggerFactory.getLogger(LabConsumers.class);

    private final LabStore store;
    private final FailureSimulator failureSimulator;
    private final KafkaTemplate<String, String> transactionalTemplate;
    private final TransactionTemplate dbTx;

    public LabConsumers(LabStore store, FailureSimulator failureSimulator,
                        @Qualifier("transactionalTemplate") KafkaTemplate<String, String> transactionalTemplate,
                        DataSourceTransactionManager dbTxManager) {
        this.store = store;
        this.failureSimulator = failureSimulator;
        this.transactionalTemplate = transactionalTemplate;
        this.dbTx = new TransactionTemplate(dbTxManager);
    }

    // ------------------------------------------------------------------ AT MOST ONCE
    @KafkaListener(id = "lab-at-most-once", topics = LabTopics.EVENTS, containerFactory = "atMostOnceFactory")
    public void atMostOnce(ConsumerRecord<String, String> rec, Acknowledgment ack) {
        LabMessage msg = received("at-most-once", rec);
        ack.acknowledge();                              // 1. commit offset FIRST: "I've got it"
        failureSimulator.maybeFail("at-most-once", msg);        // 2. crash here => offset already committed => LOST
        store.recordSideEffect("at-most-once", msg.id());  // 3. do the work
    }

    // ------------------------------------------------------------------ AT LEAST ONCE
    @KafkaListener(id = "lab-at-least-once", topics = LabTopics.EVENTS, containerFactory = "atLeastOnceFactory")
    public void atLeastOnce(ConsumerRecord<String, String> rec, Acknowledgment ack) {
        LabMessage msg = received("at-least-once", rec);
        store.recordSideEffect("at-least-once", msg.id());  // 1. do the work
        failureSimulator.maybeFail("at-least-once", msg);       // 2. crash here => offset NOT committed => redelivered => work done TWICE
        ack.acknowledge();                              // 3. commit offset LAST
    }

    // ------------------------------------------------------------------ AT LEAST ONCE + IDEMPOTENT CONSUMER
    @KafkaListener(id = "lab-idempotent", topics = LabTopics.EVENTS, containerFactory = "atLeastOnceFactory")
    public void idempotent(ConsumerRecord<String, String> rec, Acknowledgment ack) {
        LabMessage msg = received("idempotent", rec);
        dbTx.executeWithoutResult(tx -> {               // ONE DB transaction for de-dup marker + work
            if (store.tryMarkProcessed("idempotent", msg.id())) {
                store.recordSideEffect("idempotent", msg.id());
            } else {
                log.warn("[idempotent] {} already processed -> DUPLICATE SKIPPED", msg.id());
            }
        });
        failureSimulator.maybeFail("idempotent", msg);          // crash here => redelivered => de-dup check skips it
        ack.acknowledge();
    }

    // ------------------------------------------------------------------ EXACTLY ONCE (Kafka -> Kafka)
    /**
     * consume-transform-produce. The container wraps this method in a Kafka transaction:
     *   begin -> listener sends to lab.output -> offset of the input record added -> commit
     * If the listener throws, the transaction is ABORTED: the output record is written to the log
     * but marked aborted (read_committed consumers never see it), and the input offset isn't committed,
     * so the record is retried. Net effect: the output appears exactly once for read_committed readers.
     */
    @KafkaListener(id = "lab-exactly-once", topics = LabTopics.EVENTS, containerFactory = "exactlyOnceFactory")
    public void exactlyOnce(ConsumerRecord<String, String> rec) throws Exception {
        LabMessage msg = received("exactly-once", rec);
        // .get() waits until the broker has the record, so it really IS in lab.output's log before we "crash"
        // (otherwise the abort would just drop it from the producer's buffer and there'd be nothing to see).
        transactionalTemplate.send(LabTopics.OUTPUT, rec.key(), msg.id() + "|transformed").get();
        failureSimulator.maybeFail("exactly-once", msg);        // crash here => transaction aborted => output discarded
    }

    // ------------------------------------------------------------------ OBSERVERS
    /** Reads lab.output like a well-behaved downstream service: only committed data. */
    @KafkaListener(id = "lab-output-read-committed", topics = LabTopics.OUTPUT, containerFactory = "plainFactory")
    public void outputCommitted(ConsumerRecord<String, String> rec) {
        store.recordSideEffect("output-read-committed", LabMessage.parse(rec.value()).id());
    }

    /** Same topic, but read_uncommitted: it ALSO sees records from aborted transactions => duplicates. */
    @KafkaListener(id = "lab-output-read-uncommitted", topics = LabTopics.OUTPUT, containerFactory = "plainFactory",
            properties = "isolation.level=read_uncommitted")
    public void outputUncommitted(ConsumerRecord<String, String> rec) {
        store.recordSideEffect("output-read-uncommitted", LabMessage.parse(rec.value()).id());
    }

    /** Reads lab.events read_uncommitted: sees records of ABORTED producer transactions (POST /lab/produce?producer=transactional&abort=true). */
    @KafkaListener(id = "lab-events-read-uncommitted", topics = LabTopics.EVENTS, containerFactory = "plainFactory",
            properties = "isolation.level=read_uncommitted")
    public void eventsUncommitted(ConsumerRecord<String, String> rec) {
        store.recordSideEffect("events-read-uncommitted", LabMessage.parse(rec.value()).id());
    }

    // ------------------------------------------------------------------ PARTITIONING / ORDERING
    /**
     * concurrency=3 => 3 consumers in group "lab-partitioning", each owning one of the 3 partitions.
     * Watch the logs: every key is always handled by the same thread, and its seq numbers arrive in order.
     */
    @KafkaListener(id = "lab-partitioning", topics = LabTopics.PARTITIONING, containerFactory = "plainFactory",
            concurrency = "3")
    public void partitioning(ConsumerRecord<String, String> rec) {
        log.info("[PARTITIONING] thread={} partition={} offset={} key={} value={}",
                Thread.currentThread().getName(), rec.partition(), rec.offset(), rec.key(), rec.value());
    }

    private LabMessage received(String consumer, ConsumerRecord<String, String> rec) {
        LabMessage msg = LabMessage.parse(rec.value());
        log.info("[{}] received {} ({}) from {}-{}@{}", consumer, msg.id(), msg.instruction(),
                rec.topic(), rec.partition(), rec.offset());
        return msg;
    }
}
