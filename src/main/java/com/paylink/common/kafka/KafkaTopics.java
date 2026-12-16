package com.paylink.common.kafka;

public final class KafkaTopics {
    public static final String PAYMENT_EVENTS = "paylink.payment-events";
    public static final String PAYMENT_EVENTS_DLQ = "paylink.payment-events.dlq";
    public static final String RECONCILIATION_EVENTS = "paylink.reconciliation-events";

    private KafkaTopics() {
    }
}
