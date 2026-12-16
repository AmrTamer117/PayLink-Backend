package com.paylink.common.event;

public interface DomainEventPublisher {

    void publish(PaymentCompletedEvent event);

    void publish(PaymentFailedEvent event);

    void publish(PaymentUnknownEvent event);

    void publish(BillerResultReceived event);
}
