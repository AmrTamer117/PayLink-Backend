package com.paylink.payment.service;

import com.paylink.biller.model.Biller;
import com.paylink.biller.model.BillerService;
import com.paylink.biller.model.BillerStatus;
import com.paylink.biller.model.ProcessingMode;
import com.paylink.biller.service.CatalogService;
import com.paylink.common.event.DomainEventPublisher;
import com.paylink.common.event.PaymentCompletedEvent;
import com.paylink.common.event.PaymentFailedEvent;
import com.paylink.common.event.PaymentUnknownEvent;
import com.paylink.common.exception.BusinessConflictException;
import com.paylink.common.exception.InsufficientFundsException;
import com.paylink.common.exception.InvalidRequestException;
import com.paylink.common.model.BillerResult;
import com.paylink.common.model.PreferredLanguage;
import com.paylink.common.service.AuditService;
import com.paylink.common.service.ConfigurationService;
import com.paylink.fee.service.FeeService;
import com.paylink.integration.dto.BillerPaymentRequest;
import com.paylink.integration.dto.BillerPaymentResponse;
import com.paylink.integration.service.BillerGatewayService;
import com.paylink.payment.dto.CreatePaymentRequest;
import com.paylink.payment.dto.PaymentResponse;
import com.paylink.payment.model.BillInquiry;
import com.paylink.payment.model.IdempotencyRecord;
import com.paylink.payment.model.Payment;
import com.paylink.payment.model.PaymentStatus;
import com.paylink.payment.model.PaymentTransition;
import com.paylink.payment.repository.BillInquiryRepository;
import com.paylink.payment.repository.IdempotencyRecordRepository;
import com.paylink.payment.repository.PaymentRepository;
import com.paylink.payment.repository.PaymentTransitionRepository;
import com.paylink.wallet.dto.CustomerProfileDto;
import com.paylink.wallet.model.AccountStatus;
import com.paylink.wallet.model.VerificationLevel;
import com.paylink.wallet.service.WalletService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import tools.jackson.databind.ObjectMapper;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentOrchestrationTest {

    private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");
    private static final Long CUSTOMER_A = 42L;
    private static final Long CUSTOMER_B = 84L;
    private static final Long WALLET_A = 10L;
    private static final Long WALLET_B = 20L;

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

    private PaymentService paymentService;
    private PlatformTransactionManager txManager;
    private AtomicLong idSeq;

    @BeforeEach
    void setUp() {
        idSeq = new AtomicLong(100L);
        txManager = mock(PlatformTransactionManager.class);
        lenient().when(txManager.getTransaction(any(TransactionDefinition.class)))
                .thenAnswer(inv -> new SimpleTransactionStatus());

        PaymentTransitionService transitionService = new PaymentTransitionService(
                paymentRepository, paymentTransitionRepository, auditService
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
                Clock.fixed(NOW, ZoneOffset.UTC),
                txManager
        );

        lenient().when(configurationService.getDecimal(ConfigurationService.SINGLE_PAYMENT_MIN))
                .thenReturn(new BigDecimal("5.00"));
        lenient().when(configurationService.getDecimal(ConfigurationService.SINGLE_PAYMENT_MAX))
                .thenReturn(new BigDecimal("10000.00"));
        lenient().when(configurationService.getDecimal(ConfigurationService.DAILY_LIMIT_BASIC))
                .thenReturn(new BigDecimal("5000.00"));
        lenient().when(configurationService.getDecimal(ConfigurationService.DAILY_LIMIT_VERIFIED))
                .thenReturn(new BigDecimal("30000.00"));
        lenient().when(configurationService.getIntList(ConfigurationService.UNKNOWN_RETRY_MINUTES))
                .thenReturn(List.of(1, 5, 15));

        lenient().when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> {
            Payment p = inv.getArgument(0);
            if (p.getId() == null) {
                p.setId(idSeq.incrementAndGet());
            }
            return p;
        });
        lenient().when(idempotencyRecordRepository.save(any(IdempotencyRecord.class))).thenAnswer(inv -> {
            IdempotencyRecord r = inv.getArgument(0);
            if (r.getId() == null) {
                r.setId(idSeq.incrementAndGet());
            }
            return r;
        });
    }

    @Test
    void architectureAudit_PaymentServiceDoesNotInjectOtherModuleRepositoriesOrFraud() {
        List<String> forbiddenFields = new ArrayList<>();
        for (Field field : PaymentService.class.getDeclaredFields()) {
            String typeName = field.getType().getName();
            if (typeName.contains(".fraud.")) {
                forbiddenFields.add(field.getName() + ":" + typeName);
            }
            if (typeName.contains(".repository.") && !typeName.startsWith("com.paylink.payment.repository.")) {
                forbiddenFields.add(field.getName() + ":" + typeName);
            }
        }
        assertThat(forbiddenFields)
                .as("PaymentService must only call other modules via public service interfaces")
                .isEmpty();
    }

    @Test
    void orchestration_ElectroCoSuccess_CommitsHoldBeforeBillerCallThenCapturesAndPublishesEvent() {
        Biller electro = biller(1L, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService svc = service(11L, electro);
        BillInquiry inq = inquiry(10L, CUSTOMER_A, 1L, 11L, new BigDecimal("200.00"), new BigDecimal("2.50"));
        stubPrerequisites(CUSTOMER_A, WALLET_A, electro, svc, inq);
        List<PaymentTransition> transitions = captureTransitions();

        when(billerGatewayService.pay(any(BillerPaymentRequest.class))).thenAnswer(inv -> {
            BillerPaymentRequest req = inv.getArgument(0);
            return new BillerPaymentResponse(
                    "ELECTROCO", req.paymentReference(), "ELC-101",
                    BillerResult.SUCCESS, null, null, "{\"status\":\"paid\"}", NOW
            );
        });

        PaymentResponse resp = paymentService.pay(CUSTOMER_A, "idem-ec-ok", new CreatePaymentRequest(10L, null));

        assertThat(resp.state()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(transitions).extracting(PaymentTransition::getToState)
                .containsExactly(PaymentStatus.FUNDS_HELD, PaymentStatus.SENT_TO_BILLER, PaymentStatus.COMPLETED);

        // Verify holdFunds + DB commit happen BEFORE external billerGatewayService.pay(...)!
        InOrder order = inOrder(walletService, txManager, billerGatewayService, domainEventPublisher);
        order.verify(walletService).holdFunds(
                eq(WALLET_A), anyLong(), eq(CUSTOMER_A), eq(new BigDecimal("202.50")), anyString()
        );
        order.verify(txManager).commit(any());
        order.verify(billerGatewayService).pay(any(BillerPaymentRequest.class));
        order.verify(walletService).captureHold(
                eq(WALLET_A), anyLong(), eq(CUSTOMER_A),
                eq(new BigDecimal("202.50")), eq(new BigDecimal("2.50")), anyString()
        );
        order.verify(domainEventPublisher).publish(any(PaymentCompletedEvent.class));
    }

    @Test
    void orchestration_AquaCoRefusal_TransitionsFailedThenRefundedAndReleasesHold() {
        Biller aqua = biller(2L, "AQUACO", "AquaCo", ProcessingMode.SYNC);
        BillerService svc = service(12L, aqua);
        BillInquiry inq = inquiry(11L, CUSTOMER_A, 2L, 12L, new BigDecimal("150.00"), new BigDecimal("2.00"));
        stubPrerequisites(CUSTOMER_A, WALLET_A, aqua, svc, inq);
        List<PaymentTransition> transitions = captureTransitions();

        when(billerGatewayService.pay(any(BillerPaymentRequest.class))).thenAnswer(inv -> {
            BillerPaymentRequest req = inv.getArgument(0);
            return new BillerPaymentResponse(
                    "AQUACO", req.paymentReference(), null,
                    BillerResult.FAILED, "Overpayment rejected by AquaCo",
                    "AQ_ERR_OVERPAYMENT_REJECTED", "<Fault/>", NOW
            );
        });

        PaymentResponse resp = paymentService.pay(CUSTOMER_A, "idem-aq-fail", new CreatePaymentRequest(11L, null));

        assertThat(resp.state()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(transitions).extracting(PaymentTransition::getToState).containsExactly(
                PaymentStatus.FUNDS_HELD, PaymentStatus.SENT_TO_BILLER,
                PaymentStatus.FAILED, PaymentStatus.REFUNDED
        );
        verify(walletService).releaseHold(
                eq(WALLET_A), anyLong(), eq(CUSTOMER_A), eq(new BigDecimal("152.00")), anyString()
        );
        verify(walletService, never()).captureHold(any(), any(), any(), any(), any(), any());
        verify(domainEventPublisher).publish(any(PaymentFailedEvent.class));
    }

    @Test
    void orchestration_ElectroCoTimeout_TransitionsUnknownSchedulesRetryAndNeverAutoRefunds() {
        Biller electro = biller(1L, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService svc = service(11L, electro);
        BillInquiry inq = inquiry(12L, CUSTOMER_A, 1L, 11L, new BigDecimal("350.00"), new BigDecimal("2.50"));
        stubPrerequisites(CUSTOMER_A, WALLET_A, electro, svc, inq);
        List<PaymentTransition> transitions = captureTransitions();

        when(billerGatewayService.pay(any(BillerPaymentRequest.class))).thenAnswer(inv -> {
            BillerPaymentRequest req = inv.getArgument(0);
            return new BillerPaymentResponse(
                    "ELECTROCO", req.paymentReference(), null,
                    BillerResult.TIMEOUT, "ElectroCo timed out after 10s", "TIMEOUT", null, NOW
            );
        });

        PaymentResponse resp = paymentService.pay(CUSTOMER_A, "idem-ec-to", new CreatePaymentRequest(12L, null));

        assertThat(resp.state()).isEqualTo(PaymentStatus.UNKNOWN);
        assertThat(resp.nextRetryAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(transitions).extracting(PaymentTransition::getToState).containsExactly(
                PaymentStatus.FUNDS_HELD, PaymentStatus.SENT_TO_BILLER, PaymentStatus.UNKNOWN
        );
        verify(walletService, never()).releaseHold(any(), any(), any(), any(), any());
        verify(walletService, never()).captureHold(any(), any(), any(), any(), any(), any());
        verify(domainEventPublisher).publish(any(PaymentUnknownEvent.class));
    }

    @Test
    void orchestration_TopUpNetAccepted_RemainsSentToBillerWithFundsHeld() {
        Biller topup = biller(3L, "TOPUPNET", "TopUpNet", ProcessingMode.ASYNC_CALLBACK);
        BillerService svc = service(13L, topup);
        BillInquiry inq = inquiry(13L, CUSTOMER_A, 3L, 13L, new BigDecimal("50.00"), new BigDecimal("1.00"));
        stubPrerequisites(CUSTOMER_A, WALLET_A, topup, svc, inq);
        List<PaymentTransition> transitions = captureTransitions();

        when(billerGatewayService.pay(any(BillerPaymentRequest.class))).thenAnswer(inv -> {
            BillerPaymentRequest req = inv.getArgument(0);
            return new BillerPaymentResponse(
                    "TOPUPNET", req.paymentReference(), null,
                    BillerResult.ACCEPTED, null, null, "{\"status\":\"accepted\"}", NOW
            );
        });

        PaymentResponse resp = paymentService.pay(CUSTOMER_A, "idem-tu-acc", new CreatePaymentRequest(13L, null));

        assertThat(resp.state()).isEqualTo(PaymentStatus.SENT_TO_BILLER);
        assertThat(transitions).extracting(PaymentTransition::getToState)
                .containsExactly(PaymentStatus.FUNDS_HELD, PaymentStatus.SENT_TO_BILLER);
        verify(walletService, never()).captureHold(any(), any(), any(), any(), any(), any());
        verify(walletService, never()).releaseHold(any(), any(), any(), any(), any());
        verify(domainEventPublisher, never()).publish(any(PaymentCompletedEvent.class));
    }

    @Test
    void orchestration_InsufficientWalletFunds_TransitionsRejectedAndNeverCallsBiller() {
        Biller electro = biller(1L, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService svc = service(11L, electro);
        BillInquiry inq = inquiry(14L, CUSTOMER_A, 1L, 11L, new BigDecimal("500.00"), new BigDecimal("2.50"));
        stubPrerequisites(CUSTOMER_A, WALLET_A, electro, svc, inq);
        List<PaymentTransition> transitions = captureTransitions();

        doThrow(new InsufficientFundsException("Insufficient available balance"))
                .when(walletService).holdFunds(any(), any(), any(), any(), any());

        assertThatThrownBy(() -> paymentService.pay(CUSTOMER_A, "idem-nsf", new CreatePaymentRequest(14L, null)))
                .isInstanceOf(InsufficientFundsException.class);

        assertThat(transitions).extracting(PaymentTransition::getToState).containsExactly(PaymentStatus.REJECTED);
        verify(billerGatewayService, never()).pay(any());
    }

    @Test
    void orchestration_PartialPaymentAmount_RejectedBeforeTouchingWallet() {
        BillInquiry inq = inquiry(15L, CUSTOMER_A, 1L, 11L, new BigDecimal("300.00"), new BigDecimal("2.50"));
        when(idempotencyRecordRepository.findByCustomerIdAndIdempotencyKey(CUSTOMER_A, "idem-part"))
                .thenReturn(Optional.empty());
        when(billInquiryRepository.findById(15L)).thenReturn(Optional.of(inq));

        assertThatThrownBy(() -> paymentService.pay(
                CUSTOMER_A, "idem-part", new CreatePaymentRequest(15L, new BigDecimal("100.00"))
        )).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("Partial");
        verify(walletService, never()).holdFunds(any(), any(), any(), any(), any());
        verify(billerGatewayService, never()).pay(any());
    }

    @Test
    void idempotency_SameCustomerSameKeySamePayload_ReplaysWithZeroExtraCharges() {
        Biller electro = biller(1L, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService svc = service(11L, electro);
        BillInquiry inq = inquiry(16L, CUSTOMER_A, 1L, 11L, new BigDecimal("100.00"), new BigDecimal("2.50"));
        Map<String, IdempotencyRecord> store = wireInMemoryIdempotency();
        stubPrerequisitesWithoutIdem(CUSTOMER_A, WALLET_A, electro, svc, inq);

        when(billerGatewayService.pay(any(BillerPaymentRequest.class))).thenAnswer(inv -> {
            BillerPaymentRequest req = inv.getArgument(0);
            return new BillerPaymentResponse(
                    "ELECTROCO", req.paymentReference(), "ELC-R1",
                    BillerResult.SUCCESS, null, null, "{\"status\":\"paid\"}", NOW
            );
        });

        PaymentResponse first = paymentService.pay(CUSTOMER_A, "shared-key", new CreatePaymentRequest(16L, null));
        PaymentResponse replay = paymentService.pay(CUSTOMER_A, "shared-key", new CreatePaymentRequest(16L, null));

        assertThat(store).hasSize(1);
        assertThat(replay.reference()).isEqualTo(first.reference());
        assertThat(replay.state()).isEqualTo(PaymentStatus.COMPLETED);
        verify(walletService, times(1)).holdFunds(any(), any(), any(), any(), any());
        verify(billerGatewayService, times(1)).pay(any());
    }

    @Test
    void idempotency_SameCustomerSameKeyDifferentPayload_Throws409ConflictWithZeroWalletOrBillerCalls() {
        Biller electro = biller(1L, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService svc = service(11L, electro);
        BillInquiry inq1 = inquiry(17L, CUSTOMER_A, 1L, 11L, new BigDecimal("100.00"), new BigDecimal("2.50"));
        wireInMemoryIdempotency();
        stubPrerequisitesWithoutIdem(CUSTOMER_A, WALLET_A, electro, svc, inq1);

        when(billerGatewayService.pay(any(BillerPaymentRequest.class))).thenAnswer(inv -> {
            BillerPaymentRequest req = inv.getArgument(0);
            return new BillerPaymentResponse(
                    "ELECTROCO", req.paymentReference(), "ELC-R2",
                    BillerResult.SUCCESS, null, null, "{}", NOW
            );
        });

        paymentService.pay(CUSTOMER_A, "idem-conflict", new CreatePaymentRequest(17L, null));

        assertThatThrownBy(() -> paymentService.pay(
                CUSTOMER_A, "idem-conflict", new CreatePaymentRequest(99L, null)
        )).isInstanceOf(BusinessConflictException.class);

        verify(walletService, times(1)).holdFunds(any(), any(), any(), any(), any());
        verify(billerGatewayService, times(1)).pay(any());
    }

    @Test
    void idempotency_DifferentCustomerSameKey_SucceedsIndependently() {
        Biller electro = biller(1L, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService svc = service(11L, electro);
        BillInquiry inqA = inquiry(18L, CUSTOMER_A, 1L, 11L, new BigDecimal("100.00"), new BigDecimal("2.50"));
        BillInquiry inqB = inquiry(19L, CUSTOMER_B, 1L, 11L, new BigDecimal("200.00"), new BigDecimal("2.50"));
        wireInMemoryIdempotency();
        stubPrerequisitesWithoutIdem(CUSTOMER_A, WALLET_A, electro, svc, inqA);
        stubPrerequisitesWithoutIdem(CUSTOMER_B, WALLET_B, electro, svc, inqB);

        when(billerGatewayService.pay(any(BillerPaymentRequest.class))).thenAnswer(inv -> {
            BillerPaymentRequest req = inv.getArgument(0);
            return new BillerPaymentResponse(
                    "ELECTROCO", req.paymentReference(), "ELC-IND",
                    BillerResult.SUCCESS, null, null, "{}", NOW
            );
        });

        PaymentResponse respA = paymentService.pay(CUSTOMER_A, "same-key-diff-cust", new CreatePaymentRequest(18L, null));
        PaymentResponse respB = paymentService.pay(CUSTOMER_B, "same-key-diff-cust", new CreatePaymentRequest(19L, null));

        assertThat(respA.customerId()).isEqualTo(CUSTOMER_A);
        assertThat(respB.customerId()).isEqualTo(CUSTOMER_B);
        assertThat(respA.reference()).isNotEqualTo(respB.reference());
        verify(billerGatewayService, times(2)).pay(any());
    }

    @Test
    void idempotency_MissingOrBlankKey_ThrowsInvalidRequest() {
        assertThatThrownBy(() -> paymentService.pay(CUSTOMER_A, null, new CreatePaymentRequest(1L, null)))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> paymentService.pay(CUSTOMER_A, "   ", new CreatePaymentRequest(1L, null)))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void inquiryReuse_AlreadyConsumedInquiryWithDifferentIdempotencyKey_RejectedWithConflict() {
        Biller electro = biller(1L, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService svc = service(11L, electro);
        BillInquiry inq = inquiry(20L, CUSTOMER_A, 1L, 11L, new BigDecimal("100.00"), new BigDecimal("2.50"));
        wireInMemoryIdempotency();
        stubPrerequisitesWithoutIdem(CUSTOMER_A, WALLET_A, electro, svc, inq);

        List<Payment> savedPayments = new CopyOnWriteArrayList<>();
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> {
            Payment p = inv.getArgument(0);
            if (p.getId() == null) {
                p.setId(idSeq.incrementAndGet());
            }
            savedPayments.removeIf(existing -> existing.getId().equals(p.getId()));
            savedPayments.add(p);
            return p;
        });
        when(paymentRepository.existsByInquiryIdAndStateIn(eq(20L), any(Collection.class))).thenAnswer(inv -> {
            Collection<PaymentStatus> states = inv.getArgument(1);
            return savedPayments.stream()
                    .anyMatch(p -> Long.valueOf(20L).equals(p.getInquiryId()) && states.contains(p.getState()));
        });
        when(billerGatewayService.pay(any(BillerPaymentRequest.class))).thenAnswer(inv -> {
            BillerPaymentRequest req = inv.getArgument(0);
            return new BillerPaymentResponse(
                    "ELECTROCO", req.paymentReference(), "ELC-ONCE",
                    BillerResult.SUCCESS, null, null, "{}", NOW
            );
        });

        paymentService.pay(CUSTOMER_A, "key-first", new CreatePaymentRequest(20L, null));

        // Paying the SAME inquiry with a DIFFERENT Idempotency-Key must be rejected (no double charge!)
        assertThatThrownBy(() -> paymentService.pay(CUSTOMER_A, "key-second", new CreatePaymentRequest(20L, null)))
                .isInstanceOf(BusinessConflictException.class)
                .hasMessageContaining("already been used");
        verify(walletService, times(1)).holdFunds(any(), any(), any(), any(), any());
        verify(billerGatewayService, times(1)).pay(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void inquiryReuse_ConcurrentDifferentKeysSameInquiry_ExactlyOneSucceedsAndOneGetsConflict() throws Exception {
        Biller electro = biller(1L, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService svc = service(11L, electro);
        BillInquiry inq = inquiry(21L, CUSTOMER_A, 1L, 11L, new BigDecimal("100.00"), new BigDecimal("2.50"));
        wireInMemoryIdempotency();
        stubPrerequisitesWithoutIdem(CUSTOMER_A, WALLET_A, electro, svc, inq);

        List<Payment> savedPayments = new CopyOnWriteArrayList<>();
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> {
            Payment p = inv.getArgument(0);
            if (p.getId() == null) {
                p.setId(idSeq.incrementAndGet());
            }
            savedPayments.removeIf(existing -> existing.getId().equals(p.getId()));
            savedPayments.add(p);
            return p;
        });
        when(paymentRepository.existsByInquiryIdAndStateIn(eq(21L), any(Collection.class))).thenAnswer(inv -> {
            Collection<PaymentStatus> states = inv.getArgument(1);
            return savedPayments.stream()
                    .anyMatch(p -> Long.valueOf(21L).equals(p.getInquiryId()) && states.contains(p.getState()));
        });
        when(billerGatewayService.pay(any(BillerPaymentRequest.class))).thenAnswer(inv -> {
            BillerPaymentRequest req = inv.getArgument(0);
            return new BillerPaymentResponse(
                    "ELECTROCO", req.paymentReference(), "ELC-CONC",
                    BillerResult.SUCCESS, null, null, "{}", NOW
            );
        });

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger(0);
        AtomicInteger conflicts = new AtomicInteger(0);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                final String key = "concurrent-inq-key-" + i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        paymentService.pay(CUSTOMER_A, key, new CreatePaymentRequest(21L, null));
                        successes.incrementAndGet();
                    } catch (BusinessConflictException ex) {
                        conflicts.incrementAndGet();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<?> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(successes.get()).isEqualTo(1);
        assertThat(conflicts.get()).isEqualTo(1);
        verify(walletService, times(1)).holdFunds(any(), any(), any(), any(), any());
        verify(billerGatewayService, times(1)).pay(any());
    }

    @Test
    void orchestration_UnexpectedExceptionDuringBillerDispatch_TransitionsUnknownWithoutStrandingFunds() {
        Biller electro = biller(1L, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService svc = service(11L, electro);
        BillInquiry inq = inquiry(22L, CUSTOMER_A, 1L, 11L, new BigDecimal("100.00"), new BigDecimal("2.50"));
        stubPrerequisites(CUSTOMER_A, WALLET_A, electro, svc, inq);
        List<PaymentTransition> transitions = captureTransitions();

        when(billerGatewayService.pay(any(BillerPaymentRequest.class)))
                .thenThrow(new IllegalStateException("Simulated unexpected gateway failure"));

        PaymentResponse resp = paymentService.pay(CUSTOMER_A, "idem-unexp", new CreatePaymentRequest(22L, null));

        assertThat(resp.state()).isEqualTo(PaymentStatus.UNKNOWN);
        assertThat(resp.nextRetryAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(transitions).extracting(PaymentTransition::getToState).containsExactly(
                PaymentStatus.FUNDS_HELD, PaymentStatus.SENT_TO_BILLER, PaymentStatus.UNKNOWN
        );
        verify(walletService, never()).releaseHold(any(), any(), any(), any(), any());
        verify(domainEventPublisher).publish(any(PaymentUnknownEvent.class));
    }

    @Test
    void resolveFromCallbackOrRecon_SentToBillerAndUnknown_ResolvesSuccessAndFailureCleanly() {
        Biller topup = biller(3L, "TOPUPNET", "TopUpNet", ProcessingMode.ASYNC_CALLBACK);
        when(catalogService.findBillerById(3L)).thenReturn(Optional.of(topup));
        when(walletService.getCustomerProfile(CUSTOMER_A)).thenReturn(profile(CUSTOMER_A, WALLET_A));

        Payment sentSuccess = pendingPayment(301L, "PAY-CB-OK", 3L, PaymentStatus.SENT_TO_BILLER);
        when(paymentRepository.findByReference("PAY-CB-OK")).thenReturn(Optional.of(sentSuccess));
        PaymentResponse r1 = paymentService.resolveFromCallbackOrRecon("PAY-CB-OK", BillerResult.SUCCESS, "OK");
        assertThat(r1.state()).isEqualTo(PaymentStatus.COMPLETED);
        verify(walletService).captureHold(eq(WALLET_A), eq(301L), eq(CUSTOMER_A), any(), any(), any());
        verify(domainEventPublisher, times(1)).publish(any(PaymentCompletedEvent.class));

        Payment sentFail = pendingPayment(302L, "PAY-CB-FAIL", 3L, PaymentStatus.SENT_TO_BILLER);
        when(paymentRepository.findByReference("PAY-CB-FAIL")).thenReturn(Optional.of(sentFail));
        PaymentResponse r2 = paymentService.resolveFromCallbackOrRecon("PAY-CB-FAIL", BillerResult.FAILED, "Declined");
        assertThat(r2.state()).isEqualTo(PaymentStatus.REFUNDED);
        verify(walletService).releaseHold(eq(WALLET_A), eq(302L), eq(CUSTOMER_A), any(), any());
        verify(domainEventPublisher, times(1)).publish(any(PaymentFailedEvent.class));

        Payment unkSuccess = pendingPayment(303L, "PAY-UNK-OK", 3L, PaymentStatus.UNKNOWN);
        when(paymentRepository.findByReference("PAY-UNK-OK")).thenReturn(Optional.of(unkSuccess));
        PaymentResponse r3 = paymentService.resolveFromCallbackOrRecon("PAY-UNK-OK", BillerResult.SUCCESS, "Recon match");
        assertThat(r3.state()).isEqualTo(PaymentStatus.COMPLETED);
        verify(walletService).captureHold(eq(WALLET_A), eq(303L), eq(CUSTOMER_A), any(), any(), any());

        Payment unkFail = pendingPayment(304L, "PAY-UNK-FAIL", 3L, PaymentStatus.UNKNOWN);
        when(paymentRepository.findByReference("PAY-UNK-FAIL")).thenReturn(Optional.of(unkFail));
        PaymentResponse r4 = paymentService.resolveFromCallbackOrRecon("PAY-UNK-FAIL", BillerResult.FAILED, "Missing");
        assertThat(r4.state()).isEqualTo(PaymentStatus.REFUNDED);
        verify(walletService).releaseHold(eq(WALLET_A), eq(304L), eq(CUSTOMER_A), any(), any());
    }

    @Test
    void resolveFromCallbackOrRecon_TerminalStates_DoNotDoubleCaptureOrDoubleRelease() {
        for (PaymentStatus terminal : List.of(PaymentStatus.COMPLETED, PaymentStatus.REFUNDED, PaymentStatus.REJECTED)) {
            String ref = "PAY-TERM-" + terminal.name();
            Payment p = pendingPayment(400L + terminal.ordinal(), ref, 1L, terminal);
            when(paymentRepository.findByReference(ref)).thenReturn(Optional.of(p));

            PaymentResponse afterSuccess = paymentService.resolveFromCallbackOrRecon(ref, BillerResult.SUCCESS, "Late");
            PaymentResponse afterFail = paymentService.resolveFromCallbackOrRecon(ref, BillerResult.FAILED, "Late");

            assertThat(afterSuccess.state()).isEqualTo(terminal);
            assertThat(afterFail.state()).isEqualTo(terminal);
        }

        verify(walletService, never()).captureHold(any(), any(), any(), any(), any(), any());
        verify(walletService, never()).releaseHold(any(), any(), any(), any(), any());
        verify(domainEventPublisher, never()).publish(any(PaymentCompletedEvent.class));
        verify(domainEventPublisher, never()).publish(any(PaymentFailedEvent.class));
    }

    @Test
    void findPaymentsForDate_ReturnsAccurateCairoDatePaymentsForTargetBiller() {
        LocalDate date = LocalDate.of(2026, 12, 16);
        Instant cairoStart = Instant.parse("2026-12-15T22:00:00Z");
        Instant cairoEnd = Instant.parse("2026-12-16T22:00:00Z");
        Payment p1 = pendingPayment(501L, "PAY-D1", 1L, PaymentStatus.COMPLETED);
        Payment p2 = pendingPayment(502L, "PAY-D2", 1L, PaymentStatus.UNKNOWN);
        when(paymentRepository.findByBillerIdAndCreatedAtRange(1L, cairoStart, cairoEnd))
                .thenReturn(List.of(p1, p2));

        List<PaymentResponse> result = paymentService.findPaymentsForDate(1L, date);

        assertThat(result).extracting(PaymentResponse::reference).containsExactly("PAY-D1", "PAY-D2");
    }

    private Map<String, IdempotencyRecord> wireInMemoryIdempotency() {
        Map<String, IdempotencyRecord> store = new ConcurrentHashMap<>();
        when(idempotencyRecordRepository.findByCustomerIdAndIdempotencyKey(anyLong(), anyString()))
                .thenAnswer(inv -> Optional.ofNullable(store.get(inv.getArgument(0) + ":" + inv.getArgument(1))));
        when(idempotencyRecordRepository.save(any(IdempotencyRecord.class))).thenAnswer(inv -> {
            IdempotencyRecord rec = inv.getArgument(0);
            if (rec.getId() == null) {
                rec.setId(idSeq.incrementAndGet());
            }
            store.put(rec.getCustomerId() + ":" + rec.getIdempotencyKey(), rec);
            return rec;
        });
        return store;
    }

    private void stubPrerequisites(Long custId, Long walletId, Biller b, BillerService s, BillInquiry inq) {
        when(idempotencyRecordRepository.findByCustomerIdAndIdempotencyKey(eq(custId), anyString()))
                .thenReturn(Optional.empty());
        stubPrerequisitesWithoutIdem(custId, walletId, b, s, inq);
    }

    @SuppressWarnings("unchecked")
    private void stubPrerequisitesWithoutIdem(Long custId, Long walletId, Biller b, BillerService s, BillInquiry inq) {
        when(billInquiryRepository.findById(inq.getId())).thenReturn(Optional.of(inq));
        when(catalogService.getActiveBiller(b.getId())).thenReturn(b);
        when(catalogService.getActiveService(s.getId())).thenReturn(s);
        when(walletService.getCustomerProfile(custId)).thenReturn(profile(custId, walletId));
        lenient().when(paymentRepository.sumTotalAmountByCustomerIdAndStatesBetween(
                eq(custId), any(Collection.class), any(Instant.class), any(Instant.class)
        )).thenReturn(BigDecimal.ZERO);
    }

    private Biller biller(Long id, String code, String name, ProcessingMode mode) {
        return Biller.builder()
                .id(id).code(code).name(name)
                .category("UTILITY").integrationType(mode).status(BillerStatus.ACTIVE)
                .build();
    }

    private BillerService service(Long id, Biller b) {
        return BillerService.builder()
                .id(id).biller(b).name("Service")
                .minAmount(new BigDecimal("5.00")).maxAmount(new BigDecimal("10000.00"))
                .status(BillerStatus.ACTIVE).build();
    }

    private BillInquiry inquiry(Long id, Long custId, Long billerId, Long svcId, BigDecimal bill, BigDecimal fee) {
        return BillInquiry.builder()
                .id(id).customerId(custId).billerId(billerId).serviceId(svcId)
                .inputValues(Map.of("meterNumber", "10000001"))
                .billAmount(bill).serviceFee(fee).totalAmount(bill.add(fee))
                .createdAt(NOW.minusSeconds(10)).expiresAt(NOW.plusSeconds(290))
                .build();
    }

    private Payment pendingPayment(Long id, String ref, Long billerId, PaymentStatus status) {
        return Payment.builder()
                .id(id).reference(ref).customerId(CUSTOMER_A).fundingWalletId(WALLET_A)
                .billerId(billerId).serviceId(11L).inputValues(Map.of("k", "v"))
                .billAmount(new BigDecimal("100.00")).serviceFee(new BigDecimal("2.00"))
                .totalAmount(new BigDecimal("102.00")).state(status).createdAt(NOW)
                .build();
    }

    private CustomerProfileDto profile(Long custId, Long walletId) {
        return new CustomerProfileDto(
                custId, walletId, "User " + custId, "01012345678", "u" + custId + "@example.com",
                PreferredLanguage.EN, AccountStatus.ACTIVE, VerificationLevel.BASIC, false, null
        );
    }

    private List<PaymentTransition> captureTransitions() {
        List<PaymentTransition> list = new ArrayList<>();
        when(paymentTransitionRepository.save(any(PaymentTransition.class))).thenAnswer(inv -> {
            PaymentTransition t = inv.getArgument(0);
            list.add(t);
            return t;
        });
        return list;
    }
}
