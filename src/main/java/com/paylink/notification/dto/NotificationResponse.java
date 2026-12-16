package com.paylink.notification.dto;

import com.paylink.common.model.PreferredLanguage;
import com.paylink.notification.model.Channel;
import com.paylink.notification.model.DeliveryStatus;
import com.paylink.notification.model.Notification;

import java.time.Instant;

public record NotificationResponse(
        Long id,
        Channel channel,
        String messageType,
        String message,
        PreferredLanguage language,
        DeliveryStatus status,
        int retryCount,
        Instant nextRetryAt,
        String lastError,
        Instant deliveredAt,
        Instant createdAt
) {

    public static NotificationResponse from(Notification notification) {
        return new NotificationResponse(
                notification.getId(),
                notification.getChannel(),
                notification.getMessageType(),
                notification.getMessage(),
                notification.getLanguage(),
                notification.getStatus(),
                notification.getRetryCount(),
                notification.getNextRetryAt(),
                notification.getLastError(),
                notification.getDeliveredAt(),
                notification.getCreatedAt()
        );
    }
}
