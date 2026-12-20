package com.poc.lab;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.web.bind.annotation.*;

import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/lab")
public class LabController {

    private static final Logger log = LoggerFactory.getLogger(LabController.class);
    private static final List<String> GROUPS = List.of(
            "lab-at-most-once", "lab-at-least-once", "lab-idempotent", "lab-exactly-once",
            "lab-output-read-committed", "lab-output-read-uncommitted", "lab-events-read-uncommitted", "lab-partitioning");

    private final KafkaTemplate<String, String> fireAndForget;
    private final KafkaTemplate<String, String> reliable;
    private final KafkaTemplate<String, String> transactional;
    private final KafkaTemplate<String, String> vipKafkaTemplate;
    private final LabStore store;
    private final FailureSimulator failures;
    private final KafkaAdmin kafkaAdmin;
    private final KafkaListenerEndpointRegistry registry;

    public LabController(@Qualifier("fireAndForgetTemplate") KafkaTemplate<String, String> fireAndForget,
                         @Qualifier("reliableTemplate") KafkaTemplate<String, String> reliable,
                         @Qualifier("transactionalTemplate") KafkaTemplate<String, String> transactional,
                         @Qualifier("vipTemplate") KafkaTemplate<String, String> vipKafkaTemplate,
                         LabStore store, FailureSimulator failures,
                         KafkaAdmin kafkaAdmin, KafkaListenerEndpointRegistry registry) {
        this.fireAndForget = fireAndForget;
        this.reliable = reliable;
        this.transactional = transactional;
        this.vipKafkaTemplate = vipKafkaTemplate;
        this.store = store;
        this.failures = failures;
        this.kafkaAdmin = kafkaAdmin;
        this.registry = registry;
    }

    /**
     * Send `count` messages to lab.events. Every lab consumer group receives all of them.
     *
     *   instruction = ok | fail-once | fail-always | slow       (see FailureSimulator)
     *   producer    = reliable | fire-and-forget | transactional
     *   abort       = true (transactional only): send everything, then ABORT the transaction
     */
    @PostMapping("/produce")
    public Map<String, Object> produce(@RequestParam(defaultValue = "5") int count,
                                       @RequestParam(defaultValue = "ok") String instruction,
                                       @RequestParam(defaultValue = "reliable") String producer,
                                       @RequestParam(defaultValue = "false") boolean abort) throws Exception {
        String batch = UUID.randomUUID().toString().substring(0, 4);
        List<String> ids = new ArrayList<>();
        for (int i = 1; i <= count; i++) ids.add(batch + "-" + i);

        List<Map<String, Object>> sent = new ArrayList<>();
        String note;

        switch (producer) {
            case "fire-and-forget" -> {
                for (String id : ids) {
                    // acks=0: the future completes as soon as the bytes are handed to the socket.
                    RecordMetadata md = fireAndForget.send(LabTopics.EVENTS, id, id + "|" + instruction).get().getRecordMetadata();
                    store.recordProduced(id, producer);
                    sent.add(meta(id, md));
                }
                note = "acks=0: offset is -1 because the broker never confirmed anything. If the broker had been down, these would be silently lost.";
            }
            case "transactional" -> {
                try {
                    transactional.executeInTransaction(ops -> {
                        for (String id : ids) {
                            try {
                                sent.add(meta(id, ops.send(LabTopics.EVENTS, id, id + "|" + instruction).get().getRecordMetadata()));
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        }
                        if (abort) throw new IllegalStateException("abort requested");
                        return null;
                    });
                    ids.forEach(id -> store.recordProduced(id, producer));
                    note = "COMMITTED: all " + count + " records became visible atomically.";
                } catch (IllegalStateException e) {
                    note = "ABORTED: the records ARE in the log (they have offsets!) but read_committed consumers skip them. "
                            + "Only 'events-read-uncommitted' will count them. Check /lab/stats.";
                }
            }
            default -> {
                for (String id : ids) {
                    // .get() blocks until the broker acks => synchronous send. Without it, send() is async.
                    RecordMetadata md = reliable.send(LabTopics.EVENTS, id, id + "|" + instruction).get().getRecordMetadata();
                    store.recordProduced(id, "reliable");
                    sent.add(meta(id, md));
                }
                note = "acks=all + idempotent producer: every record confirmed by the broker with a real offset.";
            }
        }
        log.info("[PRODUCE] producer={} instruction={} abort={} -> {}", producer, instruction, abort, note);
        return Map.of("producer", producer, "instruction", instruction, "records", sent, "note", note,
                "next", "wait a few seconds, then GET /lab/stats");
    }

    /** Compare what each consumer did. */
    @GetMapping("/stats")
    public Map<String, Object> stats() {
        return store.stats();
    }

    @PostMapping("/reset")
    public Map<String, Object> reset() {
        store.reset();
        failures.reset();
        return Map.of("reset", true);
    }

    /**
     * PARTITIONING: send `perKey` messages for each key and report which partition each key went to.
     * Same key => always the same partition => ordered. "VIP-*" keys are pinned to partition 0 by VipPartitioner.
     */
    @PostMapping("/partitioning")
    public Map<String, Object> partitioning(@RequestParam(defaultValue = "alice,bob,carol,dave,VIP-1,VIP-2") List<String> keys,
                                            @RequestParam(defaultValue = "3") int perKey) throws Exception {
        Map<String, Set<Integer>> partitionsPerKey = new TreeMap<>();
        for (int seq = 1; seq <= perKey; seq++) {
            for (String key : keys) {
                RecordMetadata md = vipKafkaTemplate.send(LabTopics.PARTITIONING, key, key + "#" + seq).get().getRecordMetadata();
                partitionsPerKey.computeIfAbsent(key, k -> new TreeSet<>()).add(md.partition());
            }
        }
        return Map.of("partitionsPerKey", partitionsPerKey,
                "note", "each key maps to exactly ONE partition; see the [PARTITIONING] log lines for thread/ordering");
    }

    /**
     * OFFSET MANAGEMENT: committed offset vs. log end offset per group and partition. lag = end - committed.
     * (Note: transaction commit/abort MARKERS also take up an offset, so transactional topics
     * can show a small lag even when everything has been consumed.)
     */
    @GetMapping("/offsets")
    public Map<String, Object> offsets() throws Exception {
        try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (String group : GROUPS) {
                Map<TopicPartition, OffsetAndMetadata> committed = admin.listConsumerGroupOffsets(group)
                        .partitionsToOffsetAndMetadata().get(10, TimeUnit.SECONDS);
                if (committed.isEmpty()) {
                    out.put(group, "no committed offsets yet");
                    continue;
                }
                var ends = admin.listOffsets(committed.keySet().stream()
                                .collect(Collectors.toMap(tp -> tp, tp -> OffsetSpec.latest())))
                        .all().get(10, TimeUnit.SECONDS);
                Map<String, String> rows = new TreeMap<>();
                committed.forEach((tp, om) -> {
                    long end = ends.get(tp).offset();
                    rows.put(tp.toString(), "committed=" + om.offset() + " end=" + end + " lag=" + (end - om.offset()));
                });
                out.put(group, rows);
            }
            return out;
        }
    }

    /**
     * OFFSET MANAGEMENT: REPLAY. Stops the listener, moves the group's committed offsets back to
     * the beginning of its topic(s), restarts the listener => every message is consumed AGAIN.
     *   POST /lab/offsets/rewind?group=lab-at-least-once   -> duplicates pile up
     *   POST /lab/offsets/rewind?group=lab-idempotent      -> all skipped as duplicates
     * CLI equivalent (group must be inactive):
     *   kafka-consumer-groups.sh --bootstrap-server localhost:9092 --group <g> --reset-offsets --to-earliest --all-topics --execute
     */
    @PostMapping("/offsets/rewind")
    public Map<String, Object> rewind(@RequestParam String group) throws Exception {
        MessageListenerContainer container = registry.getListenerContainer(group);
        if (container == null) return Map.of("error", "unknown listener/group " + group, "known", GROUPS);

        container.stop();   // the group must have no active members before its offsets can be changed
        log.info("[OFFSETS] stopped {}, rewinding to earliest", group);
        try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
            Map<TopicPartition, OffsetAndMetadata> current = admin.listConsumerGroupOffsets(group)
                    .partitionsToOffsetAndMetadata().get(10, TimeUnit.SECONDS);
            var earliest = admin.listOffsets(current.keySet().stream()
                    .collect(Collectors.toMap(tp -> tp, tp -> OffsetSpec.earliest()))).all().get(10, TimeUnit.SECONDS);
            Map<TopicPartition, OffsetAndMetadata> target = new HashMap<>();
            earliest.forEach((tp, info) -> target.put(tp, new OffsetAndMetadata(info.offset())));

            Exception last = null;
            for (int attempt = 1; attempt <= 10; attempt++) {   // the broker may need a moment to see the group as empty
                try {
                    admin.alterConsumerGroupOffsets(group, target).all().get(10, TimeUnit.SECONDS);
                    last = null;
                    break;
                } catch (Exception e) {
                    last = e;
                    Thread.sleep(1000);
                }
            }
            if (last != null) throw last;
            log.info("[OFFSETS] {} rewound: {}", group, target);
            return Map.of("group", group, "rewoundTo", target.entrySet().stream()
                    .collect(Collectors.toMap(e -> e.getKey().toString(), e -> e.getValue().offset())));
        } finally {
            container.start();
        }
    }

    private static Map<String, Object> meta(String id, RecordMetadata md) {
        return Map.of("id", id, "partition", md.partition(), "offset", md.offset());
    }
}
