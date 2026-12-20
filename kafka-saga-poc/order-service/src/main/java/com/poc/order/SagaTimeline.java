package com.poc.order;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Writes one step of a saga to the log AND to the saga_log table (visible via GET /orders/{id}). */
@Component
public class SagaTimeline {

    private static final Logger log = LoggerFactory.getLogger(SagaTimeline.class);
    private final SagaLogRepository repo;

    public SagaTimeline(SagaLogRepository repo) {
        this.repo = repo;
    }

    public void record(Order order, String step) {
        log.info("[SAGA-{}] order={} status={} | {}", order.getMode(), order.getId(), order.getStatus(), step);
        repo.save(new SagaLogEntry(order.getId(), "[" + order.getStatus() + "] " + step));
    }
}
