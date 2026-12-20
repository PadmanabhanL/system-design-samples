package com.poc.common;

/**
 * Every topic in the system, in one place.
 *
 * Two different styles live side by side:
 *
 *  ORCHESTRATION - Commands ("do X") go to a specific service; replies come back to the orchestrator.
 *  CHOREOGRAPHY  - Events ("X happened") are published by the owner; anyone interested reacts.
 *
 * Because the two styles use DIFFERENT topics, both sagas can run at the same time without
 * interfering with each other.
 *
 * Each topic has a twin "<topic>.DLT" (dead letter topic) for messages that failed all retries.
 */
public final class Topics {
    private Topics() {}

    // ---- Orchestration (commands + replies)
    public static final String INVENTORY_COMMANDS = "saga.inventory.commands";
    public static final String PAYMENT_COMMANDS   = "saga.payment.commands";
    public static final String SAGA_REPLIES       = "saga.replies";

    // ---- Choreography (domain events)
    public static final String ORDER_EVENTS     = "order.events";
    public static final String INVENTORY_EVENTS = "inventory.events";
    public static final String PAYMENT_EVENTS   = "payment.events";

    public static final String DLT_SUFFIX = ".DLT";
}
