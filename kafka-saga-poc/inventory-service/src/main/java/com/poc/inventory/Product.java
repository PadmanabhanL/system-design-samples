package com.poc.inventory;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Version;

/**
 * OPTIMISTIC LOCKING via @Version. Two listeners (orchestration + choreography groups run on
 * different threads) can reserve the same product at the same moment. Without @Version both read
 * stock=100 and both write 98: a LOST UPDATE (we saw this happen while building the PoC).
 * With @Version the second commit fails with an OptimisticLockingFailureException; the Kafka error
 * handler RETRIES the message a second later and it succeeds against the fresh stock value.
 */
@Entity
public class Product {
    @Id
    private String id;
    private String name;
    private int stock;
    @Version
    private Long version;

    protected Product() {}

    public Product(String id, String name, int stock) {
        this.id = id;
        this.name = name;
        this.stock = stock;
    }

    public void setStock(int stock) { this.stock = stock; }
    public void take(int qty) { stock -= qty; }
    public void putBack(int qty) { stock += qty; }

    public String getId() { return id; }
    public String getName() { return name; }
    public int getStock() { return stock; }
}
