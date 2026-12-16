package com.paylink.common.event;

/**
 * Publishes payment lifecycle events through the configured event publisher.
 * Payment notification events are sent to Kafka; biller callback events remain
 * local Spring application events consumed by the payment-processing module.
 */
public interface DomainEventPublisher {

    void publish(PaymentCompletedEvent event);

    void publish(PaymentFailedEvent event);

    void publish(PaymentUnknownEvent event);

    void publish(BillerResultReceived event);
}
