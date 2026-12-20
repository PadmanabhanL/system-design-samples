package com.poc.inventory;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

import java.time.Instant;

/** One reservation per order. Needed so that compensation knows WHAT to give back. */
@Entity
public class Reservation {
    public enum Status { RESERVED, RELEASED }

    @Id
    private Long orderId;
    private String productId;
    private int quantity;
    private Status status;
    private Instant updatedAt;

    protected Reservation() {}

    public Reservation(Long orderId, String productId, int quantity) {
        this.orderId = orderId;
        this.productId = productId;
        this.quantity = quantity;
        this.status = Status.RESERVED;
        this.updatedAt = Instant.now();
    }

    public void release() {
        this.status = Status.RELEASED;
        this.updatedAt = Instant.now();
    }

    public Long getOrderId() { return orderId; }
    public String getProductId() { return productId; }
    public int getQuantity() { return quantity; }
    public Status getStatus() { return status; }
    public Instant getUpdatedAt() { return updatedAt; }
}
