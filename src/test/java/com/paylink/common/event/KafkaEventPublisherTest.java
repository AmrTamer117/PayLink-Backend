package com.paylink.common.event;

import com.paylink.common.model.BillerResult;
import com.paylink.common.model.PreferredLanguage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KafkaEventPublisherTest {

    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, PaymentNotificationEvent> kafkaTemplate = mock(KafkaTemplate.class);
    private final ApplicationEventPublisher applicationEventPublisher = mock(ApplicationEventPublisher.class);
    private final KafkaEventPublisher publisher = new KafkaEventPublisher(kafkaTemplate, applicationEventPublisher);

    @AfterEach
    void clearTransactionSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void paymentEventIsSentOnlyAfterTransactionCommit() {
        when(kafkaTemplate.send(any(String.class), any(String.class), any(PaymentNotificationEvent.class)))
                .thenReturn(CompletableFuture.completedFuture(null));
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);

        publisher.publish(completedEvent());

        verify(kafkaTemplate, never()).send(any(String.class), any(String.class), any(PaymentNotificationEvent.class));
        TransactionSynchronizationUtils.triggerAfterCommit();
        verify(kafkaTemplate).send(eq("paylink.payment-events"), eq("PAY-TEST-1"), any(PaymentNotificationEvent.class));
    }

    @Test
    void rolledBackTransactionDoesNotPublishPaymentEvent() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);

        publisher.publish(completedEvent());
        TransactionSynchronizationManager.clearSynchronization();

        verify(kafkaTemplate, never()).send(any(String.class), any(String.class), any(PaymentNotificationEvent.class));
    }

    @Test
    void failedUnknownAndBillerResultEvents_PublishCorrectPayloadsAndIsolateBrokerFailure() {
        when(kafkaTemplate.send(any(String.class), any(String.class), any(PaymentNotificationEvent.class)))
                .thenReturn(CompletableFuture.completedFuture(null));

        PaymentFailedEvent failed = new PaymentFailedEvent("PAY-FAIL-1", 1L, "01000000000", "AquaCo",
                new BigDecimal("100.00"), new BigDecimal("2.50"), new BigDecimal("102.50"),
                "Refused", PreferredLanguage.AR);
        PaymentUnknownEvent unknown = new PaymentUnknownEvent("PAY-UNK-1", 1L, "01000000000", "ElectroCo",
                new BigDecimal("100.00"), new BigDecimal("2.50"), new BigDecimal("102.50"),
                null, PreferredLanguage.EN);
        BillerResultReceived billerResult = new BillerResultReceived(
                "TOPUPNET", "PAY-TU-1", "TU-1", "EVT-1", BillerResult.SUCCESS,
                new BigDecimal("100.00"), "EGP", null, "{}", Instant.now()
        );

        publisher.publish(failed);
        publisher.publish(unknown);
        publisher.publish(billerResult);

        verify(kafkaTemplate).send(eq("paylink.payment-events"), eq("PAY-FAIL-1"),
                argThat(e -> PaymentNotificationEvent.PAYMENT_FAILED.equals(e.eventType())));
        verify(kafkaTemplate).send(eq("paylink.payment-events"), eq("PAY-UNK-1"),
                argThat(e -> PaymentNotificationEvent.PAYMENT_UNKNOWN.equals(e.eventType())));
        verify(applicationEventPublisher).publishEvent(billerResult);

        // Broker runtime exception must never propagate to roll back a committed payment
        when(kafkaTemplate.send(any(String.class), any(String.class), any(PaymentNotificationEvent.class)))
                .thenThrow(new RuntimeException("Kafka broker down"));
        assertThatCode(() -> publisher.publish(completedEvent())).doesNotThrowAnyException();
    }

    private PaymentCompletedEvent completedEvent() {
        return new PaymentCompletedEvent("PAY-TEST-1", 1L, "01000000000", "ElectroCo",
                new BigDecimal("100.00"), new BigDecimal("2.50"), new BigDecimal("102.50"),
                null, PreferredLanguage.EN);
    }
}
