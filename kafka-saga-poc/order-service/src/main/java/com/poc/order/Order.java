package com.poc.order;

import com.poc.common.MessageType;
import com.poc.common.SagaMessage;
import com.poc.common.SagaMode;
import jakarta.persistence.*;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "orders")
public class Order {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private String customerId;
    private String productId;
    private int quantity;
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    private SagaMode mode;

    @Enumerated(EnumType.STRING)
    private OrderStatus status;

    private String failureReason;
    private Instant createdAt;
    private Instant updatedAt;

    /**
     * Optimistic locking: the saga timeout watcher and a Kafka listener may update the same order
     * at the same moment. One of them fails and retries against the fresh state instead of silently
     * overwriting the other's change.
     */
    @Version
    private Long version;

    protected Order() {}

    public Order(String customerId, String productId, int quantity, BigDecimal amount, SagaMode mode) {
        this.customerId = customerId;
        this.productId = productId;
        this.quantity = quantity;
        this.amount = amount;
        this.mode = mode;
        this.status = OrderStatus.PENDING;
        this.createdAt = this.updatedAt = Instant.now();
    }

    /** Build a message about this order. */
    public SagaMessage toMessage(MessageType type, String reason) {
        return SagaMessage.of(type, mode, id, customerId, productId, quantity, amount, reason);
    }

    public void moveTo(OrderStatus newStatus, String reason) {
        this.status = newStatus;
        if (reason != null) this.failureReason = reason;
        this.updatedAt = Instant.now();
    }

    public Long getId() { return id; }
    public String getCustomerId() { return customerId; }
    public String getProductId() { return productId; }
    public int getQuantity() { return quantity; }
    public BigDecimal getAmount() { return amount; }
    public SagaMode getMode() { return mode; }
    public OrderStatus getStatus() { return status; }
    public String getFailureReason() { return failureReason; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
