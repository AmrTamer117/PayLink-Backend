package com.paylink.notification;

import com.paylink.common.event.PaymentCompletedEvent;
import com.paylink.common.event.PaymentFailedEvent;
import com.paylink.common.event.PaymentUnknownEvent;
import com.paylink.common.model.PreferredLanguage;
import com.paylink.common.service.ConfigurationService;
import com.paylink.notification.model.Channel;
import com.paylink.notification.model.DeliveryStatus;
import com.paylink.notification.model.Notification;
import com.paylink.notification.repository.NotificationRepository;
import com.paylink.notification.sender.EmailSender;
import com.paylink.notification.sender.PushSender;
import com.paylink.notification.sender.SmsSender;
import com.paylink.notification.service.NotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NotificationServiceTest {

    private static final Instant START_TIME = Instant.parse("2026-12-16T12:00:00Z");
    private static final Long CUSTOMER_ID = 42L;
    private static final String PHONE = "01012345678";
    private static final String BILLER_NAME = "ElectroCo";
    private static final String PAYMENT_REF = "PAY-2026-0001";
    private static final BigDecimal BILL_AMOUNT = new BigDecimal("350.00");
    private static final BigDecimal SERVICE_FEE = new BigDecimal("2.50");
    private static final BigDecimal TOTAL_AMOUNT = new BigDecimal("352.50");

    @Mock
    private NotificationRepository notificationRepository;

    @Mock
    private ConfigurationService configurationService;

    private SmsSender smsSender;
    private PushSender pushSender;
    private EmailSender emailSender;
    private MutableClock clock;
    private NotificationService notificationService;
    private List<Notification> storedNotifications;
    private AtomicLong idSequence;

    @BeforeEach
    void setUp() {
        smsSender = new SmsSender(false);
        pushSender = new PushSender();
        emailSender = new EmailSender();
        clock = new MutableClock(START_TIME);
        storedNotifications = new ArrayList<>();
        idSequence = new AtomicLong(1L);

        lenient().when(notificationRepository.save(any(Notification.class))).thenAnswer(invocation -> {
            Notification notification = invocation.getArgument(0);
            if (notification.getId() == null) {
                notification.setId(idSequence.getAndIncrement());
                storedNotifications.add(notification);
            }
            return notification;
        });

        lenient().when(notificationRepository.findByStatusAndNextRetryAtLessThanEqualOrderByNextRetryAtAsc(
                eq(DeliveryStatus.PENDING),
                any(Instant.class)
        )).thenAnswer(invocation -> {
            Instant cutoff = invocation.getArgument(1);
            return storedNotifications.stream()
                    .filter(n -> n.getStatus() == DeliveryStatus.PENDING
                            && n.getNextRetryAt() != null
                            && !n.getNextRetryAt().isAfter(cutoff))
                    .toList();
        });

        notificationService = new NotificationService(
                notificationRepository,
                List.of(smsSender, pushSender, emailSender),
                configurationService,
                clock
        );
    }

    @Test
    void renderTemplates_EnAndArVariantsIncludeAllDetailsAndDistinctLanguages() {
        PaymentCompletedEvent enCompleted = new PaymentCompletedEvent(
                PAYMENT_REF, CUSTOMER_ID, PHONE, BILLER_NAME,
                BILL_AMOUNT, SERVICE_FEE, TOTAL_AMOUNT, null, PreferredLanguage.EN
        );
        PaymentCompletedEvent arCompleted = new PaymentCompletedEvent(
                PAYMENT_REF, CUSTOMER_ID, PHONE, BILLER_NAME,
                BILL_AMOUNT, SERVICE_FEE, TOTAL_AMOUNT, null, PreferredLanguage.AR
        );

        notificationService.onPaymentCompleted(enCompleted);
        List<Notification> enRows = List.copyOf(storedNotifications);
        storedNotifications.clear();

        notificationService.onPaymentCompleted(arCompleted);
        List<Notification> arRows = List.copyOf(storedNotifications);

        assertThat(enRows).extracting(Notification::getChannel)
                .containsExactlyInAnyOrder(Channel.SMS, Channel.PUSH);
        assertThat(enRows).noneMatch(n -> n.getChannel() == Channel.EMAIL);
        assertThat(arRows).extracting(Notification::getChannel)
                .containsExactlyInAnyOrder(Channel.SMS, Channel.PUSH);

        String enMessage = enRows.get(0).getMessage();
        String arMessage = arRows.get(0).getMessage();

        assertThat(enMessage)
                .contains("Payment Completed")
                .contains(BILLER_NAME)
                .contains(PAYMENT_REF)
                .contains("350.00")
                .contains("2.50")
                .contains("352.50");
        assertThat(arMessage)
                .contains("تم الدفع بنجاح")
                .contains(BILLER_NAME)
                .contains(PAYMENT_REF)
                .contains("350.00")
                .contains("2.50")
                .contains("352.50");
        assertThat(arMessage).isNotEqualTo(enMessage);

        // Failure & Unknown & Refund confirmation variants (EN and AR)
        storedNotifications.clear();
        notificationService.onPaymentFailed(new PaymentFailedEvent(
                PAYMENT_REF, CUSTOMER_ID, PHONE, BILLER_NAME,
                BILL_AMOUNT, SERVICE_FEE, TOTAL_AMOUNT, "Biller rejected meter", PreferredLanguage.EN
        ));
        assertThat(storedNotifications.get(0).getMessage())
                .contains("Payment Failed")
                .contains("Biller rejected meter")
                .contains("352.50");

        storedNotifications.clear();
        notificationService.onPaymentUnknown(new PaymentUnknownEvent(
                PAYMENT_REF, CUSTOMER_ID, PHONE, BILLER_NAME,
                BILL_AMOUNT, SERVICE_FEE, TOTAL_AMOUNT, null, null
        ));
        assertThat(storedNotifications.get(0).getLanguage()).isEqualTo(PreferredLanguage.EN);
        assertThat(storedNotifications.get(0).getMessage()).contains("Payment Pending Confirmation");

        String enRefund = notificationService.renderRefundConfirmation(
                BILLER_NAME, PAYMENT_REF, BILL_AMOUNT, SERVICE_FEE, TOTAL_AMOUNT, PreferredLanguage.EN
        );
        String arRefund = notificationService.renderRefundConfirmation(
                BILLER_NAME, PAYMENT_REF, BILL_AMOUNT, SERVICE_FEE, TOTAL_AMOUNT, PreferredLanguage.AR
        );
        assertThat(enRefund)
                .contains("Refund Confirmed")
                .contains(BILLER_NAME)
                .contains(PAYMENT_REF)
                .contains("350.00")
                .contains("2.50")
                .contains("352.50");
        assertThat(arRefund)
                .contains("تم تأكيد استرداد المبلغ")
                .contains(BILLER_NAME)
                .contains(PAYMENT_REF)
                .contains("350.00")
                .contains("2.50")
                .contains("352.50");
        assertThat(arRefund).isNotEqualTo(enRefund);
    }

    @Test
    void retryFailedDeliveries_ExhaustsThreeConfiguredRetriesWithExactDelaysThenMarksUndelivered() {
        when(configurationService.getInt(ConfigurationService.NOTIFICATION_MAX_RETRIES)).thenReturn(3);
        when(configurationService.getIntList(ConfigurationService.NOTIFICATION_RETRY_SECONDS))
                .thenReturn(List.of(30, 120, 600));
        smsSender.setSimulatedOutage(true);

        notificationService.onPaymentCompleted(new PaymentCompletedEvent(
                PAYMENT_REF, CUSTOMER_ID, PHONE, BILLER_NAME,
                BILL_AMOUNT, SERVICE_FEE, TOTAL_AMOUNT, null, PreferredLanguage.EN
        ));

        Notification sms = storedNotifications.stream()
                .filter(n -> n.getChannel() == Channel.SMS)
                .findFirst()
                .orElseThrow();

        // Initial attempt failed (not counted as a retry yet) -> scheduled +30s
        assertThat(sms.getStatus()).isEqualTo(DeliveryStatus.PENDING);
        assertThat(sms.getRetryCount()).isEqualTo(0);
        assertThat(sms.getNextRetryAt()).isEqualTo(START_TIME.plusSeconds(30));
        assertThat(sms.getLastError()).contains("simulated SMS provider outage");

        // Before 30s elapses, retry job must not run it early
        clock.advanceSeconds(29);
        notificationService.retryFailedDeliveries();
        assertThat(sms.getRetryCount()).isEqualTo(0);

        // Retry 1 at T + 30s -> fails -> retryCount=1, nextRetryAt = +120s
        clock.advanceSeconds(1);
        Instant retry1Time = clock.instant();
        notificationService.retryFailedDeliveries();
        assertThat(sms.getStatus()).isEqualTo(DeliveryStatus.PENDING);
        assertThat(sms.getRetryCount()).isEqualTo(1);
        assertThat(sms.getNextRetryAt()).isEqualTo(retry1Time.plusSeconds(120));

        // Retry 2 at T + 30s + 120s -> fails -> retryCount=2, nextRetryAt = +600s
        clock.advanceSeconds(120);
        Instant retry2Time = clock.instant();
        notificationService.retryFailedDeliveries();
        assertThat(sms.getStatus()).isEqualTo(DeliveryStatus.PENDING);
        assertThat(sms.getRetryCount()).isEqualTo(2);
        assertThat(sms.getNextRetryAt()).isEqualTo(retry2Time.plusSeconds(600));

        // Retry 3 at T + 30s + 120s + 600s -> fails -> retryCount=3, UNDELIVERED
        clock.advanceSeconds(600);
        notificationService.retryFailedDeliveries();
        assertThat(sms.getStatus()).isEqualTo(DeliveryStatus.UNDELIVERED);
        assertThat(sms.getRetryCount()).isEqualTo(3);
        assertThat(sms.getNextRetryAt()).isNull();
        assertThat(sms.getDeliveredAt()).isNull();
    }

    @Test
    void retryFailedDeliveries_WhenOutageRecovers_MarksNotificationDelivered() {
        when(configurationService.getInt(ConfigurationService.NOTIFICATION_MAX_RETRIES)).thenReturn(3);
        when(configurationService.getIntList(ConfigurationService.NOTIFICATION_RETRY_SECONDS))
                .thenReturn(List.of(30, 120, 600));
        smsSender.setSimulatedOutage(true);

        notificationService.onPaymentCompleted(new PaymentCompletedEvent(
                PAYMENT_REF, CUSTOMER_ID, PHONE, BILLER_NAME,
                BILL_AMOUNT, SERVICE_FEE, TOTAL_AMOUNT, null, PreferredLanguage.EN
        ));

        Notification sms = storedNotifications.stream()
                .filter(n -> n.getChannel() == Channel.SMS)
                .findFirst()
                .orElseThrow();

        // Retry 1 fails, then SMS provider recovers before Retry 2
        clock.advanceSeconds(30);
        notificationService.retryFailedDeliveries();
        assertThat(sms.getRetryCount()).isEqualTo(1);
        assertThat(sms.getStatus()).isEqualTo(DeliveryStatus.PENDING);

        smsSender.setSimulatedOutage(false);
        clock.advanceSeconds(120);
        Instant recoveryTime = clock.instant();
        notificationService.retryFailedDeliveries();

        assertThat(sms.getStatus()).isEqualTo(DeliveryStatus.DELIVERED);
        assertThat(sms.getRetryCount()).isEqualTo(2);
        assertThat(sms.getDeliveredAt()).isEqualTo(recoveryTime);
        assertThat(sms.getNextRetryAt()).isNull();
        assertThat(sms.getLastError()).isNull();
    }

    @Test
    void deliveryFailureIsolation_SmsOutageDoesNotThrowAndDoesNotBlockPushOrTouchPaymentModule() {
        when(configurationService.getInt(ConfigurationService.NOTIFICATION_MAX_RETRIES)).thenReturn(3);
        when(configurationService.getIntList(ConfigurationService.NOTIFICATION_RETRY_SECONDS))
                .thenReturn(List.of(30, 120, 600));
        smsSender.setSimulatedOutage(true);

        PaymentCompletedEvent event = new PaymentCompletedEvent(
                PAYMENT_REF, CUSTOMER_ID, PHONE, BILLER_NAME,
                BILL_AMOUNT, SERVICE_FEE, TOTAL_AMOUNT, null, PreferredLanguage.EN
        );

        assertThatCode(() -> notificationService.onPaymentCompleted(event))
                .doesNotThrowAnyException();

        assertThat(storedNotifications).hasSize(2);
        Notification sms = storedNotifications.stream()
                .filter(n -> n.getChannel() == Channel.SMS)
                .findFirst()
                .orElseThrow();
        Notification push = storedNotifications.stream()
                .filter(n -> n.getChannel() == Channel.PUSH)
                .findFirst()
                .orElseThrow();

        assertThat(sms.getStatus()).isEqualTo(DeliveryStatus.PENDING);
        assertThat(sms.getLastError()).contains("simulated SMS provider outage");
        assertThat(push.getStatus()).isEqualTo(DeliveryStatus.DELIVERED);
        assertThat(push.getDeliveredAt()).isEqualTo(START_TIME);

        // Verify NotificationService has zero dependencies on any payment repository or service
        List<String> dependencyPackages = Arrays.stream(NotificationService.class.getDeclaredFields())
                .map(Field::getType)
                .map(Class::getName)
                .toList();
        assertThat(dependencyPackages).noneMatch(name -> name.startsWith("com.paylink.payment."));
    }

    private static final class MutableClock extends Clock {

        private Instant current;

        private MutableClock(Instant initial) {
            this.current = initial;
        }

        void advanceSeconds(long seconds) {
            this.current = this.current.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
