package com.paylink.notification.service;

import com.paylink.common.event.PaymentCompletedEvent;
import com.paylink.common.event.PaymentFailedEvent;
import com.paylink.common.event.PaymentNotificationEvent;
import com.paylink.common.event.PaymentUnknownEvent;
import com.paylink.common.model.PreferredLanguage;
import com.paylink.common.service.ConfigurationService;
import com.paylink.notification.model.Channel;
import com.paylink.notification.model.DeliveryStatus;
import com.paylink.notification.model.Notification;
import com.paylink.notification.repository.NotificationRepository;
import com.paylink.notification.sender.ChannelSender;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
public class NotificationService {

    public static final String TYPE_PAYMENT_COMPLETED = "PAYMENT_COMPLETED";
    public static final String TYPE_PAYMENT_FAILED = "PAYMENT_FAILED";
    public static final String TYPE_PAYMENT_UNKNOWN = "PAYMENT_UNKNOWN";
    public static final String TYPE_REFUND_CONFIRMED = "REFUND_CONFIRMED";

    private static final List<Channel> PAYMENT_EVENT_CHANNELS = List.of(Channel.SMS, Channel.PUSH);
    private static final int MONEY_SCALE = 2;
    private static final int MAX_ERROR_LENGTH = 500;

    private final NotificationRepository notificationRepository;
    private final Map<Channel, ChannelSender> sendersByChannel;
    private final ConfigurationService configurationService;
    private final Clock clock;

    public NotificationService(
            NotificationRepository notificationRepository,
            List<ChannelSender> channelSenders,
            ConfigurationService configurationService,
            Clock clock
    ) {
        this.notificationRepository = notificationRepository;
        this.sendersByChannel = new EnumMap<>(Channel.class);
        for (ChannelSender sender : channelSenders) {
            this.sendersByChannel.put(sender.supportedChannel(), sender);
        }
        this.configurationService = configurationService;
        this.clock = clock;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onPaymentCompleted(PaymentCompletedEvent event) {
        if (event == null) {
            return;
        }
        PreferredLanguage language = resolveLanguage(event.preferredLanguage());
        String message = renderPaymentMessage(
                TYPE_PAYMENT_COMPLETED,
                event.billerName(),
                event.paymentRef(),
                event.billAmount(),
                event.serviceFee(),
                event.totalAmount(),
                event.failureReason(),
                language
        );
        dispatchPaymentChannels(event.customerId(), TYPE_PAYMENT_COMPLETED, message, language);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onPaymentFailed(PaymentFailedEvent event) {
        if (event == null) {
            return;
        }
        PreferredLanguage language = resolveLanguage(event.preferredLanguage());
        String message = renderPaymentMessage(
                TYPE_PAYMENT_FAILED,
                event.billerName(),
                event.paymentRef(),
                event.billAmount(),
                event.serviceFee(),
                event.totalAmount(),
                event.failureReason(),
                language
        );
        dispatchPaymentChannels(event.customerId(), TYPE_PAYMENT_FAILED, message, language);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onPaymentUnknown(PaymentUnknownEvent event) {
        if (event == null) {
            return;
        }
        PreferredLanguage language = resolveLanguage(event.preferredLanguage());
        String message = renderPaymentMessage(
                TYPE_PAYMENT_UNKNOWN,
                event.billerName(),
                event.paymentRef(),
                event.billAmount(),
                event.serviceFee(),
                event.totalAmount(),
                event.failureReason(),
                language
        );
        dispatchPaymentChannels(event.customerId(), TYPE_PAYMENT_UNKNOWN, message, language);
    }

    /** Kafka entry point for completed payments. Each event is handled in its own transaction. */
    @Transactional
    public void onPaymentCompleted(PaymentNotificationEvent event) {
        if (event == null) {
            return;
        }
        PreferredLanguage language = resolveLanguage(event.preferredLanguage());
        String message = renderPaymentMessage(TYPE_PAYMENT_COMPLETED, event.billerName(), event.paymentRef(),
                event.billAmount(), event.serviceFee(), event.totalAmount(), event.failureReason(), language);
        dispatchPaymentChannels(event.customerId(), TYPE_PAYMENT_COMPLETED, message, language);
    }

    /** Kafka entry point for failed payments. */
    @Transactional
    public void onPaymentFailed(PaymentNotificationEvent event) {
        if (event == null) {
            return;
        }
        PreferredLanguage language = resolveLanguage(event.preferredLanguage());
        String message = renderPaymentMessage(TYPE_PAYMENT_FAILED, event.billerName(), event.paymentRef(),
                event.billAmount(), event.serviceFee(), event.totalAmount(), event.failureReason(), language);
        dispatchPaymentChannels(event.customerId(), TYPE_PAYMENT_FAILED, message, language);
    }

    /** Kafka entry point for payments whose biller outcome is still unknown. */
    @Transactional
    public void onPaymentUnknown(PaymentNotificationEvent event) {
        if (event == null) {
            return;
        }
        PreferredLanguage language = resolveLanguage(event.preferredLanguage());
        String message = renderPaymentMessage(TYPE_PAYMENT_UNKNOWN, event.billerName(), event.paymentRef(),
                event.billAmount(), event.serviceFee(), event.totalAmount(), event.failureReason(), language);
        dispatchPaymentChannels(event.customerId(), TYPE_PAYMENT_UNKNOWN, message, language);
    }

    @Scheduled(fixedDelayString = "${paylink.notification.retry-poll-ms:5000}")
    @Transactional
    public void retryFailedDeliveries() {
        Instant now = clock.instant();
        List<Notification> dueNotifications = notificationRepository
                .findByStatusAndNextRetryAtLessThanEqualOrderByNextRetryAtAsc(DeliveryStatus.PENDING, now);
        if (dueNotifications.isEmpty()) {
            return;
        }

        int maxRetries = configurationService.getInt(ConfigurationService.NOTIFICATION_MAX_RETRIES);
        List<Integer> retryDelays = configurationService.getIntList(ConfigurationService.NOTIFICATION_RETRY_SECONDS);

        for (Notification notification : dueNotifications) {
            attemptRetry(notification, maxRetries, retryDelays);
        }
    }

    @Transactional(readOnly = true)
    public List<Notification> getNotificationsForUser(Long userId) {
        return notificationRepository.findByUserIdOrderByCreatedAtDesc(userId);
    }

    @Transactional(readOnly = true)
    public Page<Notification> getNotificationsForUser(Long userId, Pageable pageable) {
        return notificationRepository.findByUserIdOrderByCreatedAtDesc(userId, pageable);
    }

    public String renderPaymentMessage(
            String messageType,
            String billerName,
            String paymentRef,
            BigDecimal billAmount,
            BigDecimal serviceFee,
            BigDecimal totalAmount,
            String failureReason,
            PreferredLanguage preferredLanguage
    ) {
        PreferredLanguage language = resolveLanguage(preferredLanguage);
        String bill = formatAmount(billAmount);
        String fee = formatAmount(serviceFee);
        String total = formatAmount(totalAmount);
        String safeBiller = billerName != null ? billerName : "";
        String safeRef = paymentRef != null ? paymentRef : "";
        boolean hasReason = failureReason != null && !failureReason.isBlank();

        if (language == PreferredLanguage.AR) {
            String outcomeAr = switch (messageType) {
                case TYPE_PAYMENT_COMPLETED -> "تم الدفع بنجاح";
                case TYPE_PAYMENT_FAILED -> "فشلت عملية الدفع";
                case TYPE_PAYMENT_UNKNOWN -> "حالة الدفع قيد التحقق";
                case TYPE_REFUND_CONFIRMED -> "تم تأكيد استرداد المبلغ";
                default -> messageType;
            };
            StringBuilder sb = new StringBuilder();
            sb.append("PayLink - ").append(outcomeAr)
                    .append(" | الجهة: ").append(safeBiller)
                    .append(" | المرجع: ").append(safeRef)
                    .append(" | الفاتورة: ").append(bill).append(" EGP")
                    .append(" | الرسوم: ").append(fee).append(" EGP")
                    .append(" | الإجمالي: ").append(total).append(" EGP");
            if (hasReason) {
                sb.append(" | السبب: ").append(failureReason.trim());
            }
            return sb.toString();
        }

        String outcomeEn = switch (messageType) {
            case TYPE_PAYMENT_COMPLETED -> "Payment Completed";
            case TYPE_PAYMENT_FAILED -> "Payment Failed";
            case TYPE_PAYMENT_UNKNOWN -> "Payment Pending Confirmation";
            case TYPE_REFUND_CONFIRMED -> "Refund Confirmed";
            default -> messageType;
        };
        StringBuilder sb = new StringBuilder();
        sb.append("PayLink - ").append(outcomeEn)
                .append(" | Biller: ").append(safeBiller)
                .append(" | Ref: ").append(safeRef)
                .append(" | Bill: ").append(bill).append(" EGP")
                .append(" | Fee: ").append(fee).append(" EGP")
                .append(" | Total: ").append(total).append(" EGP");
        if (hasReason) {
            sb.append(" | Reason: ").append(failureReason.trim());
        }
        return sb.toString();
    }

    public String renderRefundConfirmation(
            String billerName,
            String paymentRef,
            BigDecimal billAmount,
            BigDecimal serviceFee,
            BigDecimal totalAmount,
            PreferredLanguage preferredLanguage
    ) {
        return renderPaymentMessage(
                TYPE_REFUND_CONFIRMED,
                billerName,
                paymentRef,
                billAmount,
                serviceFee,
                totalAmount,
                null,
                preferredLanguage
        );
    }

    private void dispatchPaymentChannels(
            Long userId,
            String messageType,
            String message,
            PreferredLanguage language
    ) {
        for (Channel channel : PAYMENT_EVENT_CHANNELS) {
            try {
                Notification notification = Notification.builder()
                        .userId(userId)
                        .channel(channel)
                        .messageType(messageType)
                        .message(message)
                        .language(language)
                        .status(DeliveryStatus.PENDING)
                        .retryCount(0)
                        .createdAt(clock.instant())
                        .build();
                notification = notificationRepository.save(notification);
                attemptInitialDelivery(notification);
            } catch (Exception ex) {
                log.error("Notification dispatch isolated failure for userId={} channel={} type={}: {}",
                        userId, channel, messageType, ex.getMessage(), ex);
            }
        }
    }

    private void attemptInitialDelivery(Notification notification) {
        try {
            deliverThroughSender(notification);
            markDelivered(notification);
        } catch (Exception ex) {
            log.warn("Initial {} delivery failed for notification id={}: {}",
                    notification.getChannel(), notification.getId(), ex.getMessage());
            int maxRetries = configurationService.getInt(ConfigurationService.NOTIFICATION_MAX_RETRIES);
            List<Integer> retryDelays = configurationService.getIntList(
                    ConfigurationService.NOTIFICATION_RETRY_SECONDS
            );
            notification.setLastError(truncateError(ex.getMessage()));
            if (maxRetries <= 0) {
                notification.setStatus(DeliveryStatus.UNDELIVERED);
                notification.setNextRetryAt(null);
            } else {
                notification.setStatus(DeliveryStatus.PENDING);
                notification.setNextRetryAt(clock.instant().plusSeconds(delayForAttemptIndex(retryDelays, 0)));
            }
            notificationRepository.save(notification);
        }
    }

    private void attemptRetry(Notification notification, int maxRetries, List<Integer> retryDelays) {
        int nextRetryCount = notification.getRetryCount() + 1;
        notification.setRetryCount(nextRetryCount);

        try {
            deliverThroughSender(notification);
            markDelivered(notification);
        } catch (Exception ex) {
            log.warn("Retry {}/{} failed for {} notification id={}: {}",
                    nextRetryCount, maxRetries, notification.getChannel(), notification.getId(), ex.getMessage());
            notification.setLastError(truncateError(ex.getMessage()));
            if (nextRetryCount >= maxRetries) {
                notification.setStatus(DeliveryStatus.UNDELIVERED);
                notification.setNextRetryAt(null);
            } else {
                notification.setStatus(DeliveryStatus.PENDING);
                notification.setNextRetryAt(
                        clock.instant().plusSeconds(delayForAttemptIndex(retryDelays, nextRetryCount))
                );
            }
            notificationRepository.save(notification);
        }
    }

    private void deliverThroughSender(Notification notification) {
        ChannelSender sender = sendersByChannel.get(notification.getChannel());
        if (sender == null) {
            throw new IllegalStateException("No ChannelSender registered for channel: " + notification.getChannel());
        }
        sender.send(notification);
    }

    private void markDelivered(Notification notification) {
        notification.setStatus(DeliveryStatus.DELIVERED);
        notification.setDeliveredAt(clock.instant());
        notification.setNextRetryAt(null);
        notification.setLastError(null);
        notificationRepository.save(notification);
    }

    private int delayForAttemptIndex(List<Integer> retryDelays, int index) {
        if (retryDelays.isEmpty()) {
            throw new IllegalStateException(
                    "Configuration key " + ConfigurationService.NOTIFICATION_RETRY_SECONDS + " must not be empty"
            );
        }
        int boundedIndex = Math.min(index, retryDelays.size() - 1);
        return retryDelays.get(boundedIndex);
    }

    private PreferredLanguage resolveLanguage(PreferredLanguage preferredLanguage) {
        return preferredLanguage != null ? preferredLanguage : PreferredLanguage.EN;
    }

    private String formatAmount(BigDecimal amount) {
        BigDecimal safe = amount != null ? amount : BigDecimal.ZERO;
        return safe.setScale(MONEY_SCALE, RoundingMode.HALF_UP).toPlainString();
    }

    private String truncateError(String message) {
        if (message == null || message.isBlank()) {
            return "Delivery failed";
        }
        if (message.length() <= MAX_ERROR_LENGTH) {
            return message;
        }
        return message.substring(0, MAX_ERROR_LENGTH);
    }
}
