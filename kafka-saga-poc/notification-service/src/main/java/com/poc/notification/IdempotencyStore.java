package com.poc.notification;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * IDEMPOTENT CONSUMER (Redis flavour). Compare with inventory-service (Postgres table).
 *
 * Key: "processed:{consumerGroup}:{messageId}". The group is part of the key because each group
 * (email, sms) must process every message ONCE: email having sent it doesn't mean sms has.
 *
 * Order matters: we mark a message as processed only AFTER the side effect succeeded. Marking
 * first would turn a failure into a silently dropped message (at-most-once).
 * The gap that remains: a crash between "send email" and "mark" means a duplicate email after
 * redelivery. Redis and the email provider can't share a transaction, so for external side
 * effects "at-least-once + idempotency" is the best you can do. Real providers often accept an
 * idempotency key to close that gap.
 *
 * TTL: we only need to remember ids for as long as a duplicate can realistically show up.
 */
@Component
public class IdempotencyStore {

    private static final Duration TTL = Duration.ofDays(1);
    private final StringRedisTemplate redis;

    public IdempotencyStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public boolean alreadyProcessed(String group, String messageId) {
        return Boolean.TRUE.equals(redis.hasKey(key(group, messageId)));
    }

    public void markProcessed(String group, String messageId) {
        redis.opsForValue().set(key(group, messageId), "1", TTL);
    }

    private static String key(String group, String messageId) {
        return "processed:" + group + ":" + messageId;
    }
}
