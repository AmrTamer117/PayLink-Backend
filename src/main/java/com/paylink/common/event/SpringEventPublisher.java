package com.paylink.common.event;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.util.Objects;

@Component
@ConditionalOnProperty(name = "paylink.notifications.kafka.enabled", havingValue = "false")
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
