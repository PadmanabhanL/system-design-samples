package com.poc.lab;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.ContainerProperties.AckMode;
import org.springframework.kafka.listener.DefaultAfterRollbackProcessor;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.transaction.KafkaTransactionManager;
import org.springframework.util.backoff.FixedBackOff;

import javax.sql.DataSource;
import java.util.HashMap;
import java.util.Map;

/**
 * All producer and consumer flavours of the lab, side by side, so the differences are explicit.
 *
 *  PRODUCERS
 *   fireAndForget : acks=0, no retries          -> at-most-once on the producer side (no broker confirmation)
 *   reliable      : acks=all, idempotence=true  -> at-least-once, and broker de-dups producer retries
 *   transactional : + transactional.id          -> atomic multi-record writes (all or nothing), the basis of EOS
 *   vip           : reliable + custom partitioner
 *
 *  CONSUMER CONTAINER FACTORIES
 *   atMostOnce    : manual ack, error handler with NO retries
 *   atLeastOnce   : manual ack, error handler with 3 retries
 *   exactlyOnce   : Kafka transaction around each record: consumed offset + produced output committed atomically
 *   plain         : record ack, used by observers
 */
@Configuration
public class LabKafkaConfig {

    private static final Logger log = LoggerFactory.getLogger(LabKafkaConfig.class);

    @Value("${spring.kafka.bootstrap-servers}")
    private String bootstrap;

    // ------------------------------------------------------------------ producers

    private Map<String, Object> producerProps() {
        Map<String, Object> p = new HashMap<>();
        p.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        p.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        p.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        return p;
    }

    @Bean
    public KafkaTemplate<String, String> fireAndForgetTemplate() {
        Map<String, Object> p = producerProps();
        p.put(ProducerConfig.ACKS_CONFIG, "0");                  // don't wait for the broker at all
        p.put(ProducerConfig.RETRIES_CONFIG, 0);
        p.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, false);  // idempotence requires acks=all
        return new KafkaTemplate<>(new DefaultKafkaProducerFactory<>(p));
    }

    @Bean
    public KafkaTemplate<String, String> reliableTemplate() {
        Map<String, Object> p = producerProps();
        p.put(ProducerConfig.ACKS_CONFIG, "all");                // wait until all in-sync replicas have it
        p.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);   // retries can't create duplicates
        return new KafkaTemplate<>(new DefaultKafkaProducerFactory<>(p));
    }

    @Bean
    public ProducerFactory<String, String> transactionalProducerFactory() {
        Map<String, Object> p = producerProps();
        p.put(ProducerConfig.ACKS_CONFIG, "all");
        p.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
        DefaultKafkaProducerFactory<String, String> pf = new DefaultKafkaProducerFactory<>(p);
        pf.setTransactionIdPrefix("lab-tx-");                     // turns the producer transactional
        return pf;
    }

    @Bean
    public KafkaTemplate<String, String> transactionalTemplate(ProducerFactory<String, String> transactionalProducerFactory) {
        return new KafkaTemplate<>(transactionalProducerFactory);
    }

    @Bean
    public KafkaTemplate<String, String> vipTemplate() {
        Map<String, Object> p = producerProps();
        p.put(ProducerConfig.PARTITIONER_CLASS_CONFIG, VipPartitioner.class);
        return new KafkaTemplate<>(new DefaultKafkaProducerFactory<>(p));
    }

    // ------------------------------------------------------------------ transactions

    /** Kafka transactions (for the exactly-once consumer). */
    @Bean
    public KafkaTransactionManager<String, String> kafkaTransactionManager(
            ProducerFactory<String, String> transactionalProducerFactory) {
        return new KafkaTransactionManager<>(transactionalProducerFactory);
    }

    /**
     * Because we declare a KafkaTransactionManager, Boot no longer auto-creates the JDBC one,
     * so we declare it ourselves (used by the idempotent consumer's DB transaction).
     */
    @Bean
    @Primary
    public DataSourceTransactionManager transactionManager(DataSource dataSource) {
        return new DataSourceTransactionManager(dataSource);
    }

    // ------------------------------------------------------------------ consumers

    @Bean
    public ConsumerFactory<String, String> labConsumerFactory() {
        Map<String, Object> c = new HashMap<>();
        c.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        c.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        c.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        c.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        // We decide when offsets are committed. (The classic way to get at-most-once is
        // enable.auto.commit=true: offsets are committed on a timer, whether you've finished or not.)
        c.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        // Only see records from COMMITTED transactions. Individual listeners override this to compare.
        c.put(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed");
        return new DefaultKafkaConsumerFactory<>(c);
    }

    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, String> atMostOnceFactory(ConsumerFactory<String, String> cf) {
        var f = baseFactory(cf, AckMode.MANUAL_IMMEDIATE);
        f.setCommonErrorHandler(new DefaultErrorHandler(
                (rec, ex) -> log.error("[AT-MOST-ONCE] processing failed for {} -> NOT retried, message is LOST", rec.value()),
                new FixedBackOff(0L, 0L)));                       // 0 retries
        return f;
    }

    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, String> atLeastOnceFactory(ConsumerFactory<String, String> cf) {
        var f = baseFactory(cf, AckMode.MANUAL_IMMEDIATE);
        DefaultErrorHandler eh = new DefaultErrorHandler(
                (rec, ex) -> log.error("[RETRY] giving up on {} after retries", rec.value()),
                new FixedBackOff(500L, 3L));                      // up to 3 redeliveries, 500 ms apart
        eh.setRetryListeners((rec, ex, attempt) ->
                log.warn("[RETRY] {} failed (attempt {}), will be REDELIVERED", rec.value(), attempt));
        f.setCommonErrorHandler(eh);
        return f;
    }

    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, String> exactlyOnceFactory(
            ConsumerFactory<String, String> cf, KafkaTransactionManager<String, String> ktm) {
        var f = baseFactory(cf, AckMode.RECORD);
        // The container begins a Kafka transaction before calling the listener. Records sent via the
        // transactional template join it, and the consumed offset is added to the same transaction
        // (sendOffsetsToTransaction). Commit = output visible AND offset advanced. Abort = neither.
        f.getContainerProperties().setKafkaAwareTransactionManager(ktm);
        f.setAfterRollbackProcessor(new DefaultAfterRollbackProcessor<>(
                (rec, ex) -> log.error("[EXACTLY-ONCE] giving up on {}", rec.value()),
                new FixedBackOff(500L, 3L)));
        return f;
    }

    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, String> plainFactory(ConsumerFactory<String, String> cf) {
        return baseFactory(cf, AckMode.RECORD);
    }

    private ConcurrentKafkaListenerContainerFactory<String, String> baseFactory(ConsumerFactory<String, String> cf, AckMode ackMode) {
        var f = new ConcurrentKafkaListenerContainerFactory<String, String>();
        f.setConsumerFactory(cf);
        f.getContainerProperties().setAckMode(ackMode);
        return f;
    }
}
