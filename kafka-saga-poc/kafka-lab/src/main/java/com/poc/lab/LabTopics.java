package com.poc.lab;

public final class LabTopics {
    private LabTopics() {}

    /** Input for the delivery-guarantee consumers. EVERY consumer group reads every message. */
    public static final String EVENTS = "lab.events";
    /** Output of the exactly-once consume-transform-produce consumer. */
    public static final String OUTPUT = "lab.output";
    /** Partitioning / ordering demo. */
    public static final String PARTITIONING = "lab.partitioning";
}
