package com.paylink.common.event;

import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;

import java.util.Objects;

@RequiredArgsConstructor
public class SpringEventPublisher implements DomainEventPublisher {

    private final ApplicationEventPublisher applicationEventPublisher;

    @Override
    public void publish(PaymentCompletedEvent event) {
        applicationEventPublisher.publishEvent(Objects.requireNonNull(event, "event must not be null"));
    }

    @Override
    public void publish(PaymentFailedEvent event) {
        applicationEventPublisher.publishEvent(Objects.requireNonNull(event, "event must not be null"));
    }

    @Override
    public void publish(PaymentUnknownEvent event) {
        applicationEventPublisher.publishEvent(Objects.requireNonNull(event, "event must not be null"));
    }

    @Override
    public void publish(BillerResultReceived event) {
        applicationEventPublisher.publishEvent(Objects.requireNonNull(event, "event must not be null"));
    }
}
