package com.poc.notification;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Watches EVERY dead letter topic (topicPattern ".*\.DLT") across all services.
 *
 * The value is read as a plain String (overriding the JSON deserializer), because a DLT can hold
 * anything, including the malformed bytes that caused the failure in the first place.
 *
 * The DeadLetterPublishingRecoverer adds headers that explain what went wrong; we print them.
 * In real life you'd alert on this, fix the bug, then "re-drive" the DLT messages back to the main topic.
 */
@Component
public class DlqMonitor {

    private static final Logger log = LoggerFactory.getLogger(DlqMonitor.class);
    private final List<Map<String, Object>> deadLetters = new CopyOnWriteArrayList<>();

    @KafkaListener(topicPattern = ".*\\.DLT", groupId = "dlq-monitor",
            properties = "value.deserializer=org.apache.kafka.common.serialization.StringDeserializer")
    public void onDeadLetter(ConsumerRecord<String, String> record) {
        Map<String, Object> info = Map.of(
                "dltTopic", record.topic(),
                "originalTopic", header(record, KafkaHeaders.DLT_ORIGINAL_TOPIC),
                "originalOffset", header(record, KafkaHeaders.DLT_ORIGINAL_OFFSET),
                "failedConsumerGroup", header(record, KafkaHeaders.DLT_ORIGINAL_CONSUMER_GROUP),
                "exception", header(record, KafkaHeaders.DLT_EXCEPTION_FQCN),
                "rootCause", header(record, KafkaHeaders.DLT_EXCEPTION_CAUSE_FQCN),
                "error", header(record, KafkaHeaders.DLT_EXCEPTION_MESSAGE),
                "key", String.valueOf(record.key()),
                "value", String.valueOf(record.value()));
        deadLetters.add(info);
        log.error("[DLQ-MONITOR] dead letter received: {}", info);
    }

    public List<Map<String, Object>> deadLetters() {
        return deadLetters;
    }

    private static String header(ConsumerRecord<?, ?> record, String name) {
        Header h = record.headers().lastHeader(name);
        if (h == null) return "-";
        byte[] v = h.value();
        // offsets are written as 8-byte longs, everything else as UTF-8 text
        if (KafkaHeaders.DLT_ORIGINAL_OFFSET.equals(name) && v.length == Long.BYTES) {
            return String.valueOf(java.nio.ByteBuffer.wrap(v).getLong());
        }
        return new String(v, StandardCharsets.UTF_8);
    }
}
