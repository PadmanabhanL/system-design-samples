package com.poc.payment;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * orderId is the primary key: AT MOST ONE payment per order, enforced by the database.
 * This is "natural" idempotency: a business key, rather than a separate processed_messages table
 * (compare with inventory-service).
 */
@Entity
public class Payment {
    /** REFUNDED = compensated after a charge; CANCELLED = tombstone: order cancelled before we charged. */
    public enum Status { COMPLETED, FAILED, REFUNDED, CANCELLED }

    @Id
    private Long orderId;
    private String customerId;
    private BigDecimal amount;
    @Enumerated(EnumType.STRING)
    private Status status;
    private String reason;
    private Instant createdAt;

    protected Payment() {}

    public Payment(Long orderId, String customerId, BigDecimal amount, Status status, String reason) {
        this.orderId = orderId;
        this.customerId = customerId;
        this.amount = amount;
        this.status = status;
        this.reason = reason;
        this.createdAt = Instant.now();
    }

    public void refund(String why) {
        this.status = Status.REFUNDED;
        this.reason = why;
    }

    public Long getOrderId() { return orderId; }
    public String getCustomerId() { return customerId; }
    public BigDecimal getAmount() { return amount; }
    public Status getStatus() { return status; }
    public String getReason() { return reason; }
    public Instant getCreatedAt() { return createdAt; }
}
