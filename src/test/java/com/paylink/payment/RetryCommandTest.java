package com.paylink.payment;

import com.paylink.biller.model.Biller;
import com.paylink.biller.model.BillerStatus;
import com.paylink.biller.model.ProcessingMode;
import com.paylink.biller.service.CatalogService;
import com.paylink.common.event.DomainEventPublisher;
import com.paylink.common.event.PaymentCompletedEvent;
import com.paylink.common.event.PaymentFailedEvent;
import com.paylink.common.event.PaymentUnknownEvent;
import com.paylink.common.model.BillerResult;
import com.paylink.common.model.PreferredLanguage;
import com.paylink.common.service.AuditService;
import com.paylink.common.service.ConfigurationService;
import com.paylink.fee.service.FeeService;
import com.paylink.integration.dto.BillerPaymentResponse;
import com.paylink.integration.service.BillerGatewayService;
import com.paylink.payment.command.PaymentCommand;
import com.paylink.payment.command.RetryUnknownPaymentCommand;
import com.paylink.payment.model.Payment;
import com.paylink.payment.model.PaymentStatus;
import com.paylink.payment.model.PaymentTransition;
import com.paylink.payment.repository.BillInquiryRepository;
import com.paylink.payment.repository.IdempotencyRecordRepository;
import com.paylink.payment.repository.PaymentRepository;
import com.paylink.payment.repository.PaymentTransitionRepository;
import com.paylink.payment.scheduler.UnknownPaymentRetryScheduler;
import com.paylink.payment.service.PaymentService;
import com.paylink.payment.service.PaymentTransitionService;
import com.paylink.wallet.dto.CustomerProfileDto;
import com.paylink.wallet.model.AccountStatus;
import com.paylink.wallet.model.VerificationLevel;
import com.paylink.wallet.service.WalletService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RetryCommandTest {

    private static final Instant TIMEOUT_INSTANT = Instant.parse("2026-12-16T10:00:00Z");
    private static final Long PAYMENT_ID = 101L;
    private static final String PAYMENT_REF = "PAY-RETRY-0001";
    private static final Long CUSTOMER_ID = 42L;
    private static final Long WALLET_ID = 10L;
    private static final Long BILLER_ID = 1L;
    private static final Long SERVICE_ID = 11L;
    private static final String BILLER_CODE = "ELECTROCO";
    private static final String BILLER_NAME = "ElectroCo";
    private static final BigDecimal BILL_AMOUNT = new BigDecimal("350.00");
    private static final BigDecimal SERVICE_FEE = new BigDecimal("2.50");
    private static final BigDecimal TOTAL_AMOUNT = new BigDecimal("352.50");

    @Mock
    private BillInquiryRepository billInquiryRepository;
    @Mock
    private PaymentRepository paymentRepository;
    @Mock
    private PaymentTransitionRepository paymentTransitionRepository;
    @Mock
    private IdempotencyRecordRepository idempotencyRecordRepository;
    @Mock
    private AuditService auditService;
    @Mock
    private CatalogService catalogService;
    @Mock
    private FeeService feeService;
    @Mock
    private WalletService walletService;
    @Mock
    private BillerGatewayService billerGatewayService;
    @Mock
    private ConfigurationService configurationService;
    @Mock
    private DomainEventPublisher domainEventPublisher;

    private MutableClock mutableClock;
    private Map<String, Payment> paymentStore;
    private List<PaymentTransition> recordedTransitions;
    private PaymentService paymentService;
    private UnknownPaymentRetryScheduler scheduler;

    @BeforeEach
    void setUp() {
        mutableClock = new MutableClock(TIMEOUT_INSTANT);
        paymentStore = new ConcurrentHashMap<>();
        recordedTransitions = new ArrayList<>();

        PaymentTransitionService transitionService = new PaymentTransitionService(
                paymentRepository,
                paymentTransitionRepository,
                auditService
        );
        paymentService = new PaymentService(
                billInquiryRepository,
                paymentRepository,
                paymentTransitionRepository,
                idempotencyRecordRepository,
                transitionService,
                catalogService,
                feeService,
                walletService,
                billerGatewayService,
                configurationService,
                domainEventPublisher,
                new ObjectMapper(),
                mutableClock,
                (PlatformTransactionManager) null
        );
        scheduler = new UnknownPaymentRetryScheduler(
                paymentRepository,
                paymentService,
                catalogService,
                billerGatewayService,
                configurationService,
                mutableClock
        );

        lenient().when(configurationService.getIntList(ConfigurationService.UNKNOWN_RETRY_MINUTES))
                .thenReturn(List.of(1, 5, 15));

        Biller electroCo = Biller.builder()
                .id(BILLER_ID)
                .code(BILLER_CODE)
                .name(BILLER_NAME)
                .category("UTILITY")
                .integrationType(ProcessingMode.SYNC)
                .timeoutSeconds(10)
                .status(BillerStatus.ACTIVE)
                .build();
        lenient().when(catalogService.findBillerById(BILLER_ID)).thenReturn(Optional.of(electroCo));

        CustomerProfileDto profile = new CustomerProfileDto(
                CUSTOMER_ID,
                WALLET_ID,
                "Test Customer",
                "01012345678",
                "customer@paylink.test",
                PreferredLanguage.EN,
                AccountStatus.ACTIVE,
                VerificationLevel.BASIC,
                false,
                null
        );
        lenient().when(walletService.getCustomerProfile(CUSTOMER_ID)).thenReturn(profile);

        lenient().when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> {
            Payment saved = inv.getArgument(0);
            paymentStore.put(saved.getReference(), saved);
            return saved;
        });
        lenient().when(paymentRepository.findByReference(anyString())).thenAnswer(inv -> {
            String ref = inv.getArgument(0);
            return Optional.ofNullable(paymentStore.get(ref));
        });
        lenient().when(paymentRepository.findDueUnknownPayments(any(PaymentStatus.class), anyInt(), any(Instant.class)))
                .thenAnswer(inv -> {
                    PaymentStatus status = inv.getArgument(0);
                    int maxRetries = inv.getArgument(1);
                    Instant now = inv.getArgument(2);
                    return paymentStore.values().stream()
                            .filter(p -> p.getState() == status)
                            .filter(p -> p.getUnknownRetryCount() < maxRetries)
                            .filter(p -> p.getNextRetryAt() == null || !p.getNextRetryAt().isAfter(now))
                            .toList();
                });
        lenient().when(paymentTransitionRepository.save(any(PaymentTransition.class))).thenAnswer(inv -> {
            PaymentTransition transition = inv.getArgument(0);
            recordedTransitions.add(transition);
            return transition;
        });
    }

    @Test
    void confirmPath_BillerConfirmsOnRetry_CompletesCapturesOncePublishesEventAndIgnoresSecondTick() {
        Payment payment = storeUnknownPayment(TIMEOUT_INSTANT, TIMEOUT_INSTANT.plus(Duration.ofMinutes(1)));
        assertThat(payment.getNextRetryAt()).isEqualTo(TIMEOUT_INSTANT.plus(Duration.ofMinutes(1)));

        when(billerGatewayService.queryStatus(BILLER_CODE, PAYMENT_REF)).thenReturn(
                new BillerPaymentResponse(
                        BILLER_CODE,
                        PAYMENT_REF,
                        "ELC-CONFIRMED-1",
                        BillerResult.SUCCESS,
                        null,
                        null,
                        "{\"status\":\"SUCCESS\"}",
                        TIMEOUT_INSTANT.plus(Duration.ofMinutes(1))
                )
        );

        mutableClock.setInstant(TIMEOUT_INSTANT.plus(Duration.ofMinutes(1)));
        scheduler.retryDueUnknownPayments();

        assertThat(payment.getState()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(payment.getNextRetryAt()).isNull();
        assertThat(payment.getBillerReference()).isEqualTo("ELC-CONFIRMED-1");
        assertThat(recordedTransitions)
                .extracting(PaymentTransition::getFromState, PaymentTransition::getToState)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(PaymentStatus.UNKNOWN, PaymentStatus.COMPLETED));

        verify(walletService, times(1)).captureHold(
                eq(WALLET_ID),
                eq(PAYMENT_ID),
                eq(CUSTOMER_ID),
                eq(TOTAL_AMOUNT),
                eq(SERVICE_FEE),
                anyString()
        );
        verify(walletService, never()).releaseHold(any(), any(), any(), any(), any());

        ArgumentCaptor<PaymentCompletedEvent> eventCaptor = ArgumentCaptor.forClass(PaymentCompletedEvent.class);
        verify(domainEventPublisher, times(1)).publish(eventCaptor.capture());
        PaymentCompletedEvent published = eventCaptor.getValue();
        assertThat(published.paymentRef()).isEqualTo(PAYMENT_REF);
        assertThat(published.customerId()).isEqualTo(CUSTOMER_ID);
        assertThat(published.billerName()).isEqualTo(BILLER_NAME);
        assertThat(published.billAmount()).isEqualByComparingTo(BILL_AMOUNT);
        assertThat(published.serviceFee()).isEqualByComparingTo(SERVICE_FEE);
        assertThat(published.totalAmount()).isEqualByComparingTo(TOTAL_AMOUNT);

        // Second scheduler tick and direct command re-execution must not capture or query again
        mutableClock.setInstant(TIMEOUT_INSTANT.plus(Duration.ofMinutes(5)));
        scheduler.retryDueUnknownPayments();

        PaymentCommand directRetry = new RetryUnknownPaymentCommand(
                PAYMENT_REF,
                paymentRepository,
                paymentService,
                catalogService,
                billerGatewayService,
                configurationService
        );
        directRetry.execute();

        verify(billerGatewayService, times(1)).queryStatus(BILLER_CODE, PAYMENT_REF);
        verify(walletService, times(1)).captureHold(any(), any(), any(), any(), any(), any());
        verify(domainEventPublisher, times(1)).publish(any(PaymentCompletedEvent.class));
    }

    @Test
    void refusePath_BillerRefusesOnRetry_TransitionsUnknownToFailedToRefundedReleasesOnceAndNotifies() {
        Payment payment = storeUnknownPayment(TIMEOUT_INSTANT, TIMEOUT_INSTANT.plus(Duration.ofMinutes(1)));

        when(billerGatewayService.queryStatus(BILLER_CODE, PAYMENT_REF)).thenReturn(
                new BillerPaymentResponse(
                        BILLER_CODE,
                        PAYMENT_REF,
                        null,
                        BillerResult.FAILED,
                        "Payment record was not found at ElectroCo",
                        "PAYMENT_NOT_FOUND",
                        "{\"error\":\"PAYMENT_NOT_FOUND\"}",
                        TIMEOUT_INSTANT.plus(Duration.ofMinutes(1))
                )
        );

        mutableClock.setInstant(TIMEOUT_INSTANT.plus(Duration.ofMinutes(1)));
        scheduler.retryDueUnknownPayments();

        assertThat(payment.getState()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(payment.getNextRetryAt()).isNull();

        assertThat(recordedTransitions)
                .extracting(PaymentTransition::getFromState, PaymentTransition::getToState)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(PaymentStatus.UNKNOWN, PaymentStatus.FAILED),
                        org.assertj.core.groups.Tuple.tuple(PaymentStatus.FAILED, PaymentStatus.REFUNDED)
                );
        assertThat(recordedTransitions)
                .noneMatch(t -> t.getFromState() == PaymentStatus.UNKNOWN
                        && t.getToState() == PaymentStatus.REFUNDED);

        verify(walletService, times(1)).releaseHold(
                eq(WALLET_ID),
                eq(PAYMENT_ID),
                eq(CUSTOMER_ID),
                eq(TOTAL_AMOUNT),
                anyString()
        );
        verify(walletService, never()).captureHold(any(), any(), any(), any(), any(), any());

        ArgumentCaptor<PaymentFailedEvent> eventCaptor = ArgumentCaptor.forClass(PaymentFailedEvent.class);
        verify(domainEventPublisher, times(1)).publish(eventCaptor.capture());
        PaymentFailedEvent published = eventCaptor.getValue();
        assertThat(published.paymentRef()).isEqualTo(PAYMENT_REF);
        assertThat(published.customerId()).isEqualTo(CUSTOMER_ID);
        assertThat(published.totalAmount()).isEqualByComparingTo(TOTAL_AMOUNT);
        assertThat(published.failureReason()).contains("ElectroCo");

        // Second tick must not release again
        mutableClock.setInstant(TIMEOUT_INSTANT.plus(Duration.ofMinutes(5)));
        scheduler.retryDueUnknownPayments();
        verify(walletService, times(1)).releaseHold(any(), any(), any(), any(), any());
        verify(billerGatewayService, times(1)).queryStatus(BILLER_CODE, PAYMENT_REF);
    }

    @Test
    void exhaustionPath_ThreeInconclusiveRetries_UsesAbsoluteOffsetsLeavesUnknownAndNeverAutoRefunds() {
        Instant t1 = TIMEOUT_INSTANT.plus(Duration.ofMinutes(1));
        Instant t5 = TIMEOUT_INSTANT.plus(Duration.ofMinutes(5));
        Instant t15 = TIMEOUT_INSTANT.plus(Duration.ofMinutes(15));

        Payment payment = storeUnknownPayment(TIMEOUT_INSTANT, t1);
        assertThat(payment.getNextRetryAt()).isEqualTo(t1);

        when(billerGatewayService.queryStatus(BILLER_CODE, PAYMENT_REF)).thenReturn(
                new BillerPaymentResponse(
                        BILLER_CODE, PAYMENT_REF, null, BillerResult.TIMEOUT,
                        "Biller timed out", "BILLER_TIMEOUT", null, t1
                ),
                new BillerPaymentResponse(
                        BILLER_CODE, PAYMENT_REF, null, BillerResult.ACCEPTED,
                        null, "AWAITING_ASYNC_CALLBACK", null, t5
                ),
                new BillerPaymentResponse(
                        BILLER_CODE, PAYMENT_REF, null, BillerResult.FAILED,
                        "ElectroCo temporarily unavailable", "SERVICE_UNAVAILABLE", null, t15
                )
        );

        // Attempt 1 runs 20 seconds AFTER T+1m -> nextRetryAt must still be absolute T+5m (not now+5m)
        mutableClock.setInstant(t1.plusSeconds(20));
        scheduler.retryDueUnknownPayments();

        assertThat(payment.getState()).isEqualTo(PaymentStatus.UNKNOWN);
        assertThat(payment.getUnknownRetryCount()).isEqualTo(1);
        assertThat(payment.getNextRetryAt()).isEqualTo(t5);
        verify(billerGatewayService, times(1)).queryStatus(BILLER_CODE, PAYMENT_REF);

        // Just before T+5m -> not due yet
        mutableClock.setInstant(t5.minusSeconds(1));
        scheduler.retryDueUnknownPayments();
        verify(billerGatewayService, times(1)).queryStatus(BILLER_CODE, PAYMENT_REF);

        // Attempt 2 runs 30 seconds AFTER T+5m -> nextRetryAt must still be absolute T+15m (not now+15m)
        mutableClock.setInstant(t5.plusSeconds(30));
        scheduler.retryDueUnknownPayments();

        assertThat(payment.getState()).isEqualTo(PaymentStatus.UNKNOWN);
        assertThat(payment.getUnknownRetryCount()).isEqualTo(2);
        assertThat(payment.getNextRetryAt()).isEqualTo(t15);
        verify(billerGatewayService, times(2)).queryStatus(BILLER_CODE, PAYMENT_REF);

        // Just before T+15m -> not due yet
        mutableClock.setInstant(t15.minusSeconds(1));
        scheduler.retryDueUnknownPayments();
        verify(billerGatewayService, times(2)).queryStatus(BILLER_CODE, PAYMENT_REF);

        // Attempt 3 runs 45 seconds AFTER T+15m -> retries exhausted, stop scheduling, stay UNKNOWN
        mutableClock.setInstant(t15.plusSeconds(45));
        scheduler.retryDueUnknownPayments();

        assertThat(payment.getState()).isEqualTo(PaymentStatus.UNKNOWN);
        assertThat(payment.getUnknownRetryCount()).isEqualTo(3);
        assertThat(payment.getNextRetryAt()).isNull();
        verify(billerGatewayService, times(3)).queryStatus(BILLER_CODE, PAYMENT_REF);

        // Later tick after exhaustion must never query biller again
        mutableClock.setInstant(TIMEOUT_INSTANT.plus(Duration.ofMinutes(30)));
        scheduler.retryDueUnknownPayments();
        verify(billerGatewayService, times(3)).queryStatus(BILLER_CODE, PAYMENT_REF);

        // Held funds must remain untouched and no notifications or transitions may occur
        verify(walletService, never()).captureHold(any(), any(), any(), any(), any(), any());
        verify(walletService, never()).releaseHold(any(), any(), any(), any(), any());
        verify(domainEventPublisher, never()).publish(any(PaymentCompletedEvent.class));
        verify(domainEventPublisher, never()).publish(any(PaymentFailedEvent.class));
        verify(domainEventPublisher, never()).publish(any(PaymentUnknownEvent.class));
        assertThat(recordedTransitions).isEmpty();
    }

    @Test
    void futureNextRetryAt_NotDueYet_IsNotSelectedAndDoesNotQueryBiller() {
        Instant dueAt = TIMEOUT_INSTANT.plus(Duration.ofMinutes(1));
        Payment payment = storeUnknownPayment(TIMEOUT_INSTANT, dueAt);

        mutableClock.setInstant(TIMEOUT_INSTANT.plusSeconds(30));
        scheduler.retryDueUnknownPayments();

        verify(paymentRepository).findDueUnknownPayments(
                PaymentStatus.UNKNOWN, 3, TIMEOUT_INSTANT.plusSeconds(30)
        );
        verifyNoInteractions(billerGatewayService);
        verify(walletService, never()).captureHold(any(), any(), any(), any(), any(), any());
        verify(walletService, never()).releaseHold(any(), any(), any(), any(), any());
        assertThat(payment.getState()).isEqualTo(PaymentStatus.UNKNOWN);
        assertThat(payment.getUnknownRetryCount()).isZero();
        assertThat(payment.getNextRetryAt()).isEqualTo(dueAt);
    }

    private Payment storeUnknownPayment(Instant unknownSince, Instant nextRetryAt) {
        Payment payment = Payment.builder()
                .id(PAYMENT_ID)
                .reference(PAYMENT_REF)
                .customerId(CUSTOMER_ID)
                .fundingWalletId(WALLET_ID)
                .billerId(BILLER_ID)
                .serviceId(SERVICE_ID)
                .inputValues(Map.of("meterNumber", "MTR-10001"))
                .billAmount(BILL_AMOUNT)
                .serviceFee(SERVICE_FEE)
                .totalAmount(TOTAL_AMOUNT)
                .state(PaymentStatus.UNKNOWN)
                .unknownRetryCount(0)
                .unknownSince(unknownSince)
                .nextRetryAt(nextRetryAt)
                .createdAt(unknownSince)
                .updatedAt(unknownSince)
                .build();
        paymentStore.put(payment.getReference(), payment);
        return payment;
    }

    private static final class MutableClock extends Clock {

        private final AtomicReference<Instant> current;

        private MutableClock(Instant initial) {
            this.current = new AtomicReference<>(initial);
        }

        void setInstant(Instant instant) {
            current.set(instant);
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
            return current.get();
        }
    }
}
