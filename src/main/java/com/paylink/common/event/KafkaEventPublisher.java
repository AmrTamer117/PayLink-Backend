package com.paylink.common.event;

import com.paylink.common.kafka.KafkaTopics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Primary;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/** Publishes payment notifications to Kafka only after the surrounding DB transaction commits. */
@Slf4j
@Component
@Primary
@ConditionalOnProperty(name = "paylink.notifications.kafka.enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
public class KafkaEventPublisher implements DomainEventPublisher {

    private final KafkaTemplate<String, PaymentNotificationEvent> kafkaTemplate;
    private final ApplicationEventPublisher applicationEventPublisher;

    @Override
    public void publish(PaymentCompletedEvent event) {
        publishAfterCommit(PaymentNotificationEvent.from(Objects.requireNonNull(event, "event must not be null")));
    }

    @Override
    public void publish(PaymentFailedEvent event) {
        publishAfterCommit(PaymentNotificationEvent.from(Objects.requireNonNull(event, "event must not be null")));
    }

    @Override
    public void publish(PaymentUnknownEvent event) {
        publishAfterCommit(PaymentNotificationEvent.from(Objects.requireNonNull(event, "event must not be null")));
    }

    /** Biller callbacks are an internal application event, not a customer notification event. */
    @Override
    public void publish(BillerResultReceived event) {
        applicationEventPublisher.publishEvent(Objects.requireNonNull(event, "event must not be null"));
    }

    private void publishAfterCommit(PaymentNotificationEvent event) {
        Runnable send = () -> sendToKafka(event);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send.run();
                }
            });
        } else {
            // Supports calls outside a transaction (e.g. operational tools and focused tests).
            send.run();
        }
    }

    private void sendToKafka(PaymentNotificationEvent event) {
        try {
            CompletableFuture<?> result = kafkaTemplate.send(
                    KafkaTopics.PAYMENT_EVENTS, event.paymentRef(), event
            );
            result.whenComplete((metadata, error) -> {
                if (error != null) {
                    log.error("Failed to publish payment event type={} ref={} to Kafka",
                            event.eventType(), event.paymentRef(), error);
                } else {
                    log.debug("Published payment event type={} ref={} to Kafka",
                            event.eventType(), event.paymentRef());
                }
            });
        } catch (RuntimeException ex) {
            // A broker outage must not undo a payment whose database transaction already committed.
            log.error("Could not enqueue payment event type={} ref={} after commit",
                    event.eventType(), event.paymentRef(), ex);
        }
    }
}
