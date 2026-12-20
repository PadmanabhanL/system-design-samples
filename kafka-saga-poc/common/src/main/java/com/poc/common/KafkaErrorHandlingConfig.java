package com.poc.common;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.serializer.DelegatingByTypeSerializer;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import org.springframework.util.backoff.FixedBackOff;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * RETRY + DLQ, shared by every saga service (picked up by component scan of "com.poc").
 *
 * When a @KafkaListener throws:
 *   1. DefaultErrorHandler re-seeks the partition so the SAME record is delivered again
 *      (a "blocking" retry: the partition doesn't move on until this record succeeds or is given up).
 *   2. After {@link #MAX_RETRIES} retries, 1 second apart, the DeadLetterPublishingRecoverer
 *      publishes the record to "<topic>.DLT", adding headers with the exception, the original
 *      topic, the partition and the offset.
 *   3. The offset is then committed, so the consumer moves on: one poison message can't block the partition forever.
 *
 * Some failures will never succeed, so retrying them is pointless; they go straight to the DLT:
 *   - IllegalArgumentException  (our "business validation failed" signal)
 *   - DeserializationException  (malformed JSON, a "poison pill"; already non-retryable by default)
 *
 * Spring Boot auto-detects this CommonErrorHandler bean and applies it to the default listener container factory.
 */
@Configuration
public class KafkaErrorHandlingConfig {

    private static final Logger log = LoggerFactory.getLogger(KafkaErrorHandlingConfig.class);
    static final long MAX_RETRIES = 3;
    static final long RETRY_INTERVAL_MS = 1000;

    @Bean
    public DefaultErrorHandler kafkaErrorHandler(ProducerFactory<?, ?> producerFactory) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
                dltTemplate(producerFactory),
                // Same partition number in the DLT as in the source topic (the DLTs also have 3 partitions).
                (ConsumerRecord<?, ?> rec, Exception ex) -> {
                    log.error("[DLQ] Giving up on {}-{}@{} -> sending to {}{} (cause: {})",
                            rec.topic(), rec.partition(), rec.offset(), rec.topic(), Topics.DLT_SUFFIX,
                            rootMessage(ex));
                    return new TopicPartition(rec.topic() + Topics.DLT_SUFFIX, rec.partition());
                });

        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, new FixedBackOff(RETRY_INTERVAL_MS, MAX_RETRIES));
        handler.addNotRetryableExceptions(IllegalArgumentException.class);
        handler.setRetryListeners((rec, ex, attempt) ->
                log.warn("[RETRY] attempt {}/{} failed for {}-{}@{}: {}", attempt, MAX_RETRIES + 1,
                        rec.topic(), rec.partition(), rec.offset(), rootMessage(ex)));
        return handler;
    }

    /**
     * The DLT template must handle two kinds of values:
     *  - a SagaMessage (listener threw), which we re-serialize as JSON;
     *  - raw byte[] (the ErrorHandlingDeserializer could not parse it), which we forward untouched.
     */
    private KafkaTemplate<Object, Object> dltTemplate(ProducerFactory<?, ?> pf) {
        Map<Class<?>, org.apache.kafka.common.serialization.Serializer<?>> byType = new LinkedHashMap<>();
        byType.put(byte[].class, new ByteArraySerializer());
        // No fluent setters here: the copied producer config (spring.json.add.type.headers=false) configures it.
        byType.put(SagaMessage.class, new JacksonJsonSerializer<>());
        var dltPf = new DefaultKafkaProducerFactory<Object, Object>(
                new LinkedHashMap<>(pf.getConfigurationProperties()),
                cast(new StringSerializer()),
                cast(new DelegatingByTypeSerializer(byType)));
        return new KafkaTemplate<>(dltPf);
    }

    @SuppressWarnings("unchecked")
    private static <T> org.apache.kafka.common.serialization.Serializer<T> cast(
            org.apache.kafka.common.serialization.Serializer<?> s) {
        return (org.apache.kafka.common.serialization.Serializer<T>) s;
    }

    private static String rootMessage(Throwable ex) {
        Throwable t = ex;
        while (t.getCause() != null) t = t.getCause();
        return t.getClass().getSimpleName() + ": " + t.getMessage();
    }
}
