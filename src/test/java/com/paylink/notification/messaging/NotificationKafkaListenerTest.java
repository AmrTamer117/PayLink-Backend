package com.paylink.notification.messaging;

import com.paylink.common.event.PaymentNotificationEvent;
import com.paylink.common.model.PreferredLanguage;
import com.paylink.notification.service.NotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

@ExtendWith(MockitoExtension.class)
class NotificationKafkaListenerTest {

    @Mock
    private NotificationService notificationService;

    private NotificationKafkaListener listener;

    @BeforeEach
    void setUp() {
        listener = new NotificationKafkaListener(notificationService);
    }

    @Test
    void consume_NullEvent_SafelyIgnored() {
        listener.consume(null);

        verifyNoInteractions(notificationService);
    }

    @Test
    void consume_CompletedFailedAndUnknownEvents_DelegateToMatchingHandlers() {
        PaymentNotificationEvent completed = event(PaymentNotificationEvent.PAYMENT_COMPLETED, null);
        PaymentNotificationEvent failed = event(PaymentNotificationEvent.PAYMENT_FAILED, "Biller refused");
        PaymentNotificationEvent unknown = event(PaymentNotificationEvent.PAYMENT_UNKNOWN, null);

        listener.consume(completed);
        listener.consume(failed);
        listener.consume(unknown);

        verify(notificationService).onPaymentCompleted(completed);
        verify(notificationService).onPaymentFailed(failed);
        verify(notificationService).onPaymentUnknown(unknown);
        verifyNoMoreInteractions(notificationService);
    }

    @Test
    void consume_UnsupportedEventType_SafelyIgnored() {
        listener.consume(event("UNSUPPORTED_EVENT", null));

        verifyNoInteractions(notificationService);
    }

    @Test
    void consume_ServiceThrowsRuntimeException_RethrowsForKafkaErrorHandling() {
        PaymentNotificationEvent failed = event(PaymentNotificationEvent.PAYMENT_FAILED, "Refused");
        doThrow(new IllegalStateException("DB unavailable"))
                .when(notificationService).onPaymentFailed(failed);

        assertThatThrownBy(() -> listener.consume(failed))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DB unavailable");
    }

    private PaymentNotificationEvent event(String type, String reason) {
        return new PaymentNotificationEvent(
                type, "PAY-KFK-1", 42L, "01012345678", "ElectroCo",
                new BigDecimal("200.00"), new BigDecimal("2.50"), new BigDecimal("202.50"),
                reason, PreferredLanguage.EN
        );
    }
}
