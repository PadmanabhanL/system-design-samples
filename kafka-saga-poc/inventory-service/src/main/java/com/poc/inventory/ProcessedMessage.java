package com.poc.inventory;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

import java.time.Instant;

/**
 * IDEMPOTENT CONSUMER bookkeeping: "I have already handled messageId X".
 * Written in the SAME database transaction as the stock change, so the two can't get out of
 * sync: either both are committed or neither is.
 */
@Entity
public class ProcessedMessage {
    @Id
    private String messageId;
    private Instant processedAt;

    protected ProcessedMessage() {}

    public ProcessedMessage(String messageId) {
        this.messageId = messageId;
        this.processedAt = Instant.now();
    }

    public String getMessageId() { return messageId; }
    public Instant getProcessedAt() { return processedAt; }
}
