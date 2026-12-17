package com.paylink.notification.messaging;

import com.paylink.common.event.PaymentNotificationEvent;
import com.paylink.common.kafka.KafkaTopics;
import com.paylink.notification.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@ConditionalOnProperty(name = "paylink.notifications.kafka.enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
public class NotificationKafkaListener {

    private final NotificationService notificationService;

    @KafkaListener(topics = KafkaTopics.PAYMENT_EVENTS, groupId = "paylink-notifications")
    public void consume(PaymentNotificationEvent event) {
        if (event == null) {
            log.warn("Ignoring empty payment notification event");
            return;
        }
        try {
            switch (event.eventType()) {
                case PaymentNotificationEvent.PAYMENT_COMPLETED -> notificationService.onPaymentCompleted(event);
                case PaymentNotificationEvent.PAYMENT_FAILED -> notificationService.onPaymentFailed(event);
                case PaymentNotificationEvent.PAYMENT_UNKNOWN -> notificationService.onPaymentUnknown(event);
                default -> log.warn("Ignoring unsupported payment notification event type={} ref={}",
                        event.eventType(), event.paymentRef());
            }
        } catch (RuntimeException ex) {
            log.error("Could not process payment notification event type={} ref={}",
                    event.eventType(), event.paymentRef(), ex);
            throw ex;
        }
    }
}
