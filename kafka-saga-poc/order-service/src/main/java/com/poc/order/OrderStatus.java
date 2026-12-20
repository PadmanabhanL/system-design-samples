package com.poc.order;

/**
 * Order state machine.
 *
 * Orchestration: PENDING -> PAYMENT_PENDING -> CONFIRMED
 *                PENDING -> CANCELLED                          (out of stock)
 *                PAYMENT_PENDING -> COMPENSATING -> CANCELLED  (payment failed, stock released)
 *
 * Choreography:  PENDING -> INVENTORY_RESERVED -> CONFIRMED
 *                PENDING -> CANCELLED                          (out of stock)
 *                INVENTORY_RESERVED -> CANCELLED               (payment failed; inventory releases on its own)
 *
 * The current status doubles as an idempotency guard: a reply that doesn't fit the current
 * status (a duplicate or a late message) is ignored.
 */
public enum OrderStatus {
    PENDING,
    INVENTORY_RESERVED,
    PAYMENT_PENDING,
    COMPENSATING,
    CONFIRMED,
    CANCELLED
}
