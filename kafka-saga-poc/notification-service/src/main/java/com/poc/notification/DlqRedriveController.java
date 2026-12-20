package com.poc.notification;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/**
 * DLT RE-DRIVE: once the cause of the failures is fixed, move the dead letters back to their
 * original topic so they are processed again.
 *
 *   POST /dlq/redrive?dltTopic=order.events.DLT
 *
 * How:
 *  - read the DLT with a dedicated consumer group "dlq-redrive" whose committed offsets remember
 *    what was already re-driven, so calling it twice doesn't re-drive twice
 *  - copy each record's key + value bytes UNCHANGED (same key => same partition => ordering kept)
 *    to the topic named in the kafka_dlt-original-topic header, dropping the kafka_dlt-* headers
 *
 * A message whose cause is NOT fixed simply lands in the DLT again (a new record, so it waits for the NEXT call).
 * The call only handles what was in the DLT when it started, so it always terminates.
 *
 * Side effect to understand: the record goes back to the TOPIC, so EVERY consumer group of that
 * topic receives it again, not only the one that failed. That's fine only because all our consumers
 * are idempotent: the groups that already processed it skip it as a duplicate.
 * (A malformed-JSON poison pill would just fail again and land in the DLT again.)
 */
@RestController
@RequestMapping("/dlq")
public class DlqRedriveController {

    private static final Logger log = LoggerFactory.getLogger(DlqRedriveController.class);
    private final String bootstrap;
    private final FakeNotificationProvider provider;

    public DlqRedriveController(@Value("${spring.kafka.bootstrap-servers}") String bootstrap,
                                FakeNotificationProvider provider) {
        this.bootstrap = bootstrap;
        this.provider = provider;
    }

    @PostMapping("/redrive")
    public Map<String, Object> redrive(@RequestParam String dltTopic) throws Exception {
        Properties c = new Properties();
        c.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        c.put(ConsumerConfig.GROUP_ID_CONFIG, "dlq-redrive");
        c.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        c.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        c.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
        c.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
        Properties p = new Properties();
        p.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        p.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class);
        p.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class);

        List<String> moved = new ArrayList<>();
        try (var consumer = new KafkaConsumer<byte[], byte[]>(c); var producer = new KafkaProducer<byte[], byte[]>(p)) {
            List<TopicPartition> partitions = consumer.partitionsFor(dltTopic).stream()
                    .map(i -> new TopicPartition(dltTopic, i.partition())).toList();
            consumer.assign(partitions);

            // Only re-drive what is in the DLT RIGHT NOW. Without this bound, a message whose cause is NOT fixed
            // fails again, lands back in the DLT while we are still draining it, and is re-driven again: forever
            // (we hit exactly this: ~1000 copies of one message in a few minutes).
            Map<TopicPartition, Long> ends = consumer.endOffsets(partitions);
            Map<TopicPartition, OffsetAndMetadata> done = new HashMap<>();
            long deadline = System.currentTimeMillis() + 30_000;

            while (partitions.stream().anyMatch(tp -> consumer.position(tp) < ends.get(tp))
                    && System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<byte[], byte[]> rec : consumer.poll(Duration.ofSeconds(1))) {
                    TopicPartition tp = new TopicPartition(rec.topic(), rec.partition());
                    if (rec.offset() >= ends.get(tp)) continue;      // arrived after we started: leave it for the next call
                    String target = header(rec, "kafka_dlt-original-topic")
                            .orElse(dltTopic.replaceFirst("\\.DLT$", ""));
                    RecordHeaders headers = new RecordHeaders();
                    for (Header h : rec.headers()) if (!h.key().startsWith("kafka_dlt")) headers.add(h);
                    producer.send(new ProducerRecord<>(target, null, rec.key(), rec.value(), headers)).get();
                    String key = rec.key() == null ? "null" : new String(rec.key(), StandardCharsets.UTF_8);
                    moved.add(dltTopic + "@" + rec.offset() + " -> " + target + " (key " + key + ")");
                    log.info("[DLQ-REDRIVE] {}-{}@{} -> {} (key={})", dltTopic, rec.partition(), rec.offset(), target, key);
                    done.put(tp, new OffsetAndMetadata(rec.offset() + 1));
                }
                if (!done.isEmpty()) consumer.commitSync(done);      // remember exactly what was re-driven
            }
        }
        return Map.of("redriven", moved.size(), "records", moved);
    }

    /** Pretend the bug behind the failures was fixed (so re-driven messages succeed). */
    @PostMapping("/heal-provider")
    public Map<String, Object> heal(@RequestParam(defaultValue = "true") boolean healed) {
        provider.setHealed(healed);
        return Map.of("healed", healed);
    }

    private static Optional<String> header(ConsumerRecord<?, ?> rec, String name) {
        Header h = rec.headers().lastHeader(name);
        return h == null ? Optional.empty() : Optional.of(new String(h.value(), StandardCharsets.UTF_8));
    }
}
