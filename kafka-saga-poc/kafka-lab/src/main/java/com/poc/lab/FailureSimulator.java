package com.poc.lab;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Simulated failures. A lab message value looks like "<messageId>|<instruction>":
 *
 *   ok           - process normally
 *   fail-once    - the FIRST attempt of each consumer throws (simulates a crash at the worst moment);
 *                  redeliveries succeed
 *   fail-always  - every attempt throws (poison message)
 *   slow         - sleeps 20s at the critical point: run `kill -9 <pid>` meanwhile for a REAL crash,
 *                  then restart the lab and look at /lab/stats
 */
@Component
public class FailureSimulator {

    private static final Logger log = LoggerFactory.getLogger(FailureSimulator.class);
    private final Set<String> failedOnce = ConcurrentHashMap.newKeySet();

    public void maybeFail(String consumer, LabMessage msg) {
        switch (msg.instruction()) {
            case "fail-once" -> {
                if (failedOnce.add(consumer + ":" + msg.id())) {
                    log.warn("[{}] SIMULATED CRASH while processing {}", consumer, msg.id());
                    throw new IllegalStateException("simulated crash (first attempt)");
                }
            }
            case "fail-always" -> {
                log.warn("[{}] SIMULATED permanent failure for {}", consumer, msg.id());
                throw new IllegalStateException("simulated permanent failure");
            }
            case "slow" -> {
                log.warn("[{}] sleeping 20s at the critical point for {}: kill -9 me now (pid {})",
                        consumer, msg.id(), ProcessHandle.current().pid());
                try { Thread.sleep(20_000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            default -> { }
        }
    }

    public void reset() {
        failedOnce.clear();
    }

    public record LabMessage(String id, String instruction) {
        public static LabMessage parse(String value) {
            String[] parts = value.split("\\|", 2);
            return new LabMessage(parts[0], parts.length > 1 ? parts[1] : "ok");
        }
    }
}
