package com.poc.lab;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Small JDBC helper around the three lab tables (see schema.sql). */
@Component
public class LabStore {

    private final JdbcTemplate jdbc;

    public LabStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void recordProduced(String messageId, String producer) {
        jdbc.update("INSERT INTO lab_produced(message_id, producer) VALUES (?, ?) ON CONFLICT DO NOTHING", messageId, producer);
    }

    public void recordSideEffect(String consumer, String messageId) {
        jdbc.update("INSERT INTO lab_side_effects(consumer, message_id) VALUES (?, ?)", consumer, messageId);
    }

    /** @return true if this is the first time; false if (consumer, messageId) was already processed. */
    public boolean tryMarkProcessed(String consumer, String messageId) {
        return jdbc.update("INSERT INTO lab_processed(consumer, message_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
                consumer, messageId) == 1;
    }

    private static final List<String> CONSUMERS = List.of("at-most-once", "at-least-once", "idempotent",
            "output-read-committed", "output-read-uncommitted", "events-read-uncommitted");

    public Map<String, Object> stats() {
        Integer produced = jdbc.queryForObject("SELECT count(*) FROM lab_produced", Integer.class);
        Map<String, int[]> counts = new LinkedHashMap<>();
        CONSUMERS.forEach(c -> counts.put(c, new int[2]));
        jdbc.query("""
                SELECT consumer, count(*) AS processed, count(DISTINCT message_id) AS distinct_messages
                FROM lab_side_effects GROUP BY consumer""", rs -> {
            counts.put(rs.getString("consumer"), new int[]{rs.getInt("processed"), rs.getInt("distinct_messages")});
        });
        List<Map<String, Object>> perConsumer = counts.entrySet().stream().map(e -> {
            int processed = e.getValue()[0];
            int distinct = e.getValue()[1];
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("consumer", e.getKey());
            m.put("sideEffects", processed);
            m.put("distinctMessages", distinct);
            m.put("DUPLICATES", processed - distinct);
            m.put("LOST(produced-distinct)", produced - distinct);
            return m;
        }).toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("produced", produced);
        out.put("consumers", perConsumer);
        return out;
    }

    public void reset() {
        jdbc.execute("TRUNCATE lab_produced, lab_side_effects, lab_processed");
    }
}
