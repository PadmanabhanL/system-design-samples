package com.poc.notification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pretends to be an email/SMS gateway. The customerId controls the behaviour, so every
 * failure scenario can be triggered from a plain POST /orders:
 *
 *   customerId = "flaky"    -> fails the first 2 attempts, then succeeds  => RETRY works
 *   customerId = "poison"   -> always fails (RuntimeException)            => retries exhausted => DLQ
 *   customerId = "invalid"  -> IllegalArgumentException                   => NOT retryable    => DLQ at once
 *   anything else           -> succeeds
 *
 * POST /dlq/heal-provider makes "poison" and "invalid" succeed too ("the bug was fixed"),
 * so the DLT messages can be re-driven successfully.
 */
@Component
public class FakeNotificationProvider {

    private static final Logger log = LoggerFactory.getLogger(FakeNotificationProvider.class);
    private final Map<String, AtomicInteger> attempts = new ConcurrentHashMap<>();
    private final List<String> sent = new CopyOnWriteArrayList<>();
    private volatile boolean healed = false;

    public void setHealed(boolean healed) {
        this.healed = healed;
        log.info("[NOTIFY] provider healed={}", healed);
    }

    public void send(String channel, String messageId, String customerId, String text) {
        int attempt = attempts.computeIfAbsent(channel + ":" + messageId, k -> new AtomicInteger()).incrementAndGet();

        switch (healed ? "healed" : customerId) {
            case "flaky" -> {
                if (attempt <= 2) throw new IllegalStateException(channel + " gateway timeout (attempt " + attempt + ")");
            }
            case "poison" -> throw new IllegalStateException(channel + " gateway is down (attempt " + attempt + ")");
            case "invalid" -> throw new IllegalArgumentException("customer '" + customerId + "' has no valid " + channel + " address");
            default -> { }
        }

        String line = "[" + channel.toUpperCase() + "] to " + customerId + ": " + text + " (attempt " + attempt + ")";
        sent.add(line);
        log.info("[NOTIFY] SENT {}", line);
    }

    public List<String> sent() {
        return sent;
    }
}
