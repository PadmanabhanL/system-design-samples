package com.poc.order;

import jakarta.persistence.*;

import java.time.Instant;

/** A human-readable timeline of each saga, so GET /orders/{id} shows what happened, step by step. */
@Entity
@Table(name = "saga_log")
public class SagaLogEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private Long orderId;
    private String step;
    private Instant at;

    protected SagaLogEntry() {}

    public SagaLogEntry(Long orderId, String step) {
        this.orderId = orderId;
        this.step = step;
        this.at = Instant.now();
    }

    public Long getOrderId() { return orderId; }
    public String getStep() { return step; }
    public Instant getAt() { return at; }
}
