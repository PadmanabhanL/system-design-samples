package com.poc.common;

/** All message types. Commands are imperative ("RESERVE_..."), events/replies are past tense ("..._RESERVED"). */
public enum MessageType {
    // Orchestrator -> participants (commands)
    RESERVE_INVENTORY,
    RELEASE_INVENTORY,
    PROCESS_PAYMENT,
    CANCEL_PAYMENT,        // compensation: refund if charged, otherwise make sure it never gets charged

    // Participants -> orchestrator (replies) / participants -> everyone (choreography events)
    INVENTORY_RESERVED,
    INVENTORY_FAILED,
    INVENTORY_RELEASED,
    PAYMENT_COMPLETED,
    PAYMENT_FAILED,
    PAYMENT_CANCELLED,

    // Order lifecycle events (published by order-service in both styles)
    ORDER_CREATED,
    ORDER_CONFIRMED,
    ORDER_CANCELLED
}
