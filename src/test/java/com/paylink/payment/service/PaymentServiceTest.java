package com.paylink.payment.service;

import com.paylink.biller.model.Biller;
import com.paylink.biller.model.BillerService;
import com.paylink.biller.model.BillerStatus;
import com.paylink.biller.model.ProcessingMode;
import com.paylink.biller.repository.BillerRepository;
import com.paylink.biller.repository.BillerServiceRepository;
import com.paylink.biller.service.CatalogService;
import com.paylink.common.event.BillerResultReceived;
import com.paylink.common.event.DomainEventPublisher;
import com.paylink.common.event.PaymentCompletedEvent;
import com.paylink.common.event.PaymentFailedEvent;
import com.paylink.common.event.PaymentUnknownEvent;
import com.paylink.common.exception.BusinessConflictException;
import com.paylink.common.exception.InsufficientFundsException;
import com.paylink.common.exception.InvalidRequestException;
import com.paylink.common.exception.PaymentLimitExceededException;
import com.paylink.common.exception.ResourceNotFoundException;
import com.paylink.common.model.BillerResult;
import com.paylink.common.model.PreferredLanguage;
import com.paylink.common.service.AuditService;
import com.paylink.common.service.ConfigurationService;
import com.paylink.fee.service.FeeService;
import com.paylink.integration.dto.BillerInquiryRequest;
import com.paylink.integration.dto.BillerInquiryResponse;
import com.paylink.integration.dto.BillerPaymentRequest;
import com.paylink.integration.dto.BillerPaymentResponse;
import com.paylink.integration.service.BillerGatewayService;
import com.paylink.payment.dto.BillInquiryResponse;
import com.paylink.payment.dto.CreateInquiryRequest;
import com.paylink.payment.dto.CreatePaymentRequest;
import com.paylink.payment.dto.PagedPaymentResponse;
import com.paylink.payment.dto.PaymentResponse;
import com.paylink.payment.dto.SupportPaymentDetailResponse;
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
import com.paylink.wallet.model.BalanceBucket;
import com.paylink.wallet.model.LedgerEntry;
import com.paylink.wallet.model.TransactionType;
import com.paylink.wallet.model.VerificationLevel;
import com.paylink.wallet.service.WalletService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;
import tools.jackson.databind.ObjectMapper;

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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");
    private static final Long CUSTOMER_ID = 42L;
    private static final Long OTHER_CUSTOMER_ID = 84L;
    private static final Long WALLET_ID = 10L;
    private static final Long ELECTROCO_ID = 1L;
    private static final Long AQUACO_ID = 2L;
    private static final Long TOPUPNET_ID = 3L;
    private static final Long ELECTROCO_SERVICE_ID = 11L;
    private static final Long AQUACO_SERVICE_ID = 12L;
    private static final Long TOPUPNET_SERVICE_ID = 13L;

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
    private BillerRepository billerRepository;
    @Mock
    private BillerServiceRepository billerServiceRepository;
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

    private PaymentTransitionService transitionService;
    private PaymentService paymentService;
    private ObjectMapper objectMapper;
    private AtomicLong idSeq;

    @BeforeEach
    void setUp() {
        idSeq = new AtomicLong(1000L);
        objectMapper = new ObjectMapper();
        transitionService = new PaymentTransitionService(paymentRepository, paymentTransitionRepository, auditService);
        Clock fixedClock = Clock.fixed(NOW, ZoneOffset.UTC);

        paymentService = new PaymentService(
                billInquiryRepository,
                paymentRepository,
                paymentTransitionRepository,
                idempotencyRecordRepository,
                transitionService,
                catalogService,
                billerRepository,
                billerServiceRepository,
                feeService,
                walletService,
                billerGatewayService,
                configurationService,
                domainEventPublisher,
                objectMapper,
                fixedClock,
                (org.springframework.transaction.PlatformTransactionManager) null
        );

        lenient().when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> {
            Payment p = inv.getArgument(0);
            if (p.getId() == null) {
                p.setId(idSeq.getAndIncrement());
            }
            if (p.getCreatedAt() == null) {
                p.setCreatedAt(NOW);
            }
            return p;
        });
        lenient().when(paymentTransitionRepository.save(any(PaymentTransition.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        lenient().when(idempotencyRecordRepository.save(any(IdempotencyRecord.class)))
                .thenAnswer(inv -> inv.getArgument(0));
    }

    // =========================================================================
    // Bill Inquiry (FR-8)
    // =========================================================================

    @Test
    void createInquiry_ElectroCoPostpaid_ComputesFeeAndPersists5MinTtl() {
        Biller electroCo = billerOf(ELECTROCO_ID, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService service = serviceOf(ELECTROCO_SERVICE_ID, electroCo, "Electricity Bill Payment");
        Map<String, Object> inputs = Map.of("meterNumber", "10000001");

        when(catalogService.getActiveBiller(ELECTROCO_ID)).thenReturn(electroCo);
        when(catalogService.getActiveService(ELECTROCO_SERVICE_ID)).thenReturn(service);
        when(billerGatewayService.inquire(any(BillerInquiryRequest.class))).thenReturn(
                new BillerInquiryResponse(
                        "ELECTROCO", "10000001", "Ahmed Hassan",
                        new BigDecimal("350.00"), "EGP", "2026-12", "UNPAID", "{}"
                )
        );
        when(feeService.calculateFee(ELECTROCO_ID, ELECTROCO_SERVICE_ID, new BigDecimal("350.00")))
                .thenReturn(new BigDecimal("2.50"));
        when(configurationService.getInt(ConfigurationService.INQUIRY_TTL_MINUTES)).thenReturn(5);
        when(billInquiryRepository.save(any(BillInquiry.class))).thenAnswer(inv -> {
            BillInquiry inq = inv.getArgument(0);
            inq.setId(50L);
            return inq;
        });

        BillInquiryResponse resp = paymentService.createInquiry(
                CUSTOMER_ID, new CreateInquiryRequest(ELECTROCO_ID, ELECTROCO_SERVICE_ID, inputs, null)
        );

        assertThat(resp.inquiryId()).isEqualTo(50L);
        assertThat(resp.billerCode()).isEqualTo("ELECTROCO");
        assertThat(resp.billAmount()).isEqualTo(new BigDecimal("350.00"));
        assertThat(resp.serviceFee()).isEqualTo(new BigDecimal("2.50"));
        assertThat(resp.totalAmount()).isEqualTo(new BigDecimal("352.50"));
        assertThat(resp.expiresAt()).isEqualTo(NOW.plusSeconds(300));
        verify(catalogService).validateInputValues(service, inputs);
    }

    @Test
    void createInquiry_TopUpNetOpenAmount_AcceptsRequestedAmountAndComputesFee() {
        Biller topUpNet = billerOf(TOPUPNET_ID, "TOPUPNET", "TopUpNet", ProcessingMode.ASYNC_CALLBACK);
        BillerService service = serviceOf(TOPUPNET_SERVICE_ID, topUpNet, "Mobile Top-Up");
        Map<String, Object> inputs = Map.of("mobileNumber", "01012345678");

        when(catalogService.getActiveBiller(TOPUPNET_ID)).thenReturn(topUpNet);
        when(catalogService.getActiveService(TOPUPNET_SERVICE_ID)).thenReturn(service);
        when(billerGatewayService.inquire(any(BillerInquiryRequest.class))).thenReturn(
                new BillerInquiryResponse("TOPUPNET", "01012345678", null, null, "EGP", null, "AVAILABLE", null)
        );
        when(feeService.calculateFee(TOPUPNET_ID, TOPUPNET_SERVICE_ID, new BigDecimal("50.00")))
                .thenReturn(new BigDecimal("1.00"));
        when(configurationService.getInt(ConfigurationService.INQUIRY_TTL_MINUTES)).thenReturn(5);
        when(billInquiryRepository.save(any(BillInquiry.class))).thenAnswer(inv -> {
            BillInquiry inq = inv.getArgument(0);
            inq.setId(51L);
            return inq;
        });

        BillInquiryResponse resp = paymentService.createInquiry(
                CUSTOMER_ID,
                new CreateInquiryRequest(TOPUPNET_ID, TOPUPNET_SERVICE_ID, inputs, new BigDecimal("50.00"))
        );

        assertThat(resp.inquiryId()).isEqualTo(51L);
        assertThat(resp.billAmount()).isEqualTo(new BigDecimal("50.00"));
        assertThat(resp.serviceFee()).isEqualTo(new BigDecimal("1.00"));
        assertThat(resp.totalAmount()).isEqualTo(new BigDecimal("51.00"));
    }

    @Test
    void getInquiry_OtherCustomer_ThrowsAccessDeniedException() {
        BillInquiry inquiry = inquiryOf(50L, OTHER_CUSTOMER_ID, ELECTROCO_ID, ELECTROCO_SERVICE_ID,
                new BigDecimal("350.00"), new BigDecimal("2.50"), NOW.plusSeconds(300));
        when(billInquiryRepository.findById(50L)).thenReturn(Optional.of(inquiry));

        assertThatThrownBy(() -> paymentService.getInquiry(CUSTOMER_ID, 50L))
                .isInstanceOf(AccessDeniedException.class);
    }

    // =========================================================================
    // Payment Execution: ElectroCo SUCCESS, AquaCo FAILED, TIMEOUT, TopUpNet ACCEPTED
    // =========================================================================

    @Test
    void pay_ElectroCoSuccess_HoldsCapturesCompletesAndPublishesCompletedEvent() {
        Biller electroCo = billerOf(ELECTROCO_ID, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService service = serviceOf(ELECTROCO_SERVICE_ID, electroCo, "Electricity Bill Payment");
        BillInquiry inquiry = inquiryOf(50L, CUSTOMER_ID, ELECTROCO_ID, ELECTROCO_SERVICE_ID,
                new BigDecimal("350.00"), new BigDecimal("2.50"), NOW.plusSeconds(300));
        stubPayPrerequisites(electroCo, service, inquiry, VerificationLevel.BASIC, BigDecimal.ZERO);

        when(billerGatewayService.pay(any(BillerPaymentRequest.class))).thenReturn(
                new BillerPaymentResponse(
                        "ELECTROCO", "PAY-REF", "ELC-000001", BillerResult.SUCCESS,
                        null, null, "{\"status\":\"SUCCESS\"}", NOW
                )
        );

        PaymentResponse resp = paymentService.pay(CUSTOMER_ID, "idem-elc-1", new CreatePaymentRequest(50L, null));

        assertThat(resp.state()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(resp.billerReference()).isEqualTo("ELC-000001");
        assertThat(resp.totalAmount()).isEqualTo(new BigDecimal("352.50"));
        assertThat(resp.completedAt()).isNotNull();

        verify(walletService).holdFunds(eq(WALLET_ID), anyLong(), eq(CUSTOMER_ID),
                eq(new BigDecimal("352.50")), anyString());
        verify(walletService).captureHold(eq(WALLET_ID), anyLong(), eq(CUSTOMER_ID),
                eq(new BigDecimal("352.50")), eq(new BigDecimal("2.50")), anyString());
        verify(walletService, never()).releaseHold(any(), any(), any(), any(), any());
        verify(domainEventPublisher).publish(any(PaymentCompletedEvent.class));
    }

    @Test
    void pay_AquaCoRefusal_TransitionsFailedReleasesHoldRefundedAndPublishesFailedEvent_HardCase3() {
        Biller aquaCo = billerOf(AQUACO_ID, "AQUACO", "AquaCo", ProcessingMode.SYNC);
        BillerService service = serviceOf(AQUACO_SERVICE_ID, aquaCo, "Water Bill Payment");
        BillInquiry inquiry = inquiryOf(52L, CUSTOMER_ID, AQUACO_ID, AQUACO_SERVICE_ID,
                new BigDecimal("200.00"), new BigDecimal("2.50"), NOW.plusSeconds(300));
        stubPayPrerequisites(aquaCo, service, inquiry, VerificationLevel.BASIC, BigDecimal.ZERO);

        when(billerGatewayService.pay(any(BillerPaymentRequest.class))).thenReturn(
                new BillerPaymentResponse(
                        "AQUACO", "PAY-REF", null, BillerResult.FAILED,
                        "Payment amount exceeds the billed water amount due",
                        "AQ_ERR_OVERPAYMENT_REJECTED", "<soap:Fault/>", NOW
                )
        );

        PaymentResponse resp = paymentService.pay(CUSTOMER_ID, "idem-aq-fail", new CreatePaymentRequest(52L, null));

        assertThat(resp.state()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(resp.failureReason()).containsIgnoringCase("exceeds");
        verify(walletService).holdFunds(eq(WALLET_ID), anyLong(), eq(CUSTOMER_ID),
                eq(new BigDecimal("202.50")), anyString());
        verify(walletService).releaseHold(eq(WALLET_ID), anyLong(), eq(CUSTOMER_ID),
                eq(new BigDecimal("202.50")), anyString());
        verify(walletService, never()).captureHold(any(), any(), any(), any(), any(), any());
        verify(domainEventPublisher).publish(any(PaymentFailedEvent.class));
    }

    @Test
    void pay_BillerTimeout_TransitionsUnknownSchedulesRetryAndNeverAutoRefunds_HardCase2() {
        Biller electroCo = billerOf(ELECTROCO_ID, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService service = serviceOf(ELECTROCO_SERVICE_ID, electroCo, "Electricity Bill Payment");
        BillInquiry inquiry = inquiryOf(53L, CUSTOMER_ID, ELECTROCO_ID, ELECTROCO_SERVICE_ID,
                new BigDecimal("350.00"), new BigDecimal("2.50"), NOW.plusSeconds(300));
        stubPayPrerequisites(electroCo, service, inquiry, VerificationLevel.BASIC, BigDecimal.ZERO);
        when(configurationService.getIntList(ConfigurationService.UNKNOWN_RETRY_MINUTES))
                .thenReturn(List.of(1, 5, 15));

        when(billerGatewayService.pay(any(BillerPaymentRequest.class))).thenReturn(
                new BillerPaymentResponse(
                        "ELECTROCO", "PAY-REF", null, BillerResult.TIMEOUT,
                        "ElectroCo timed out", "BILLER_TIMEOUT", null, NOW
                )
        );

        PaymentResponse resp = paymentService.pay(CUSTOMER_ID, "idem-timeout", new CreatePaymentRequest(53L, null));

        assertThat(resp.state()).isEqualTo(PaymentStatus.UNKNOWN);
        assertThat(resp.nextRetryAt()).isEqualTo(NOW.plusSeconds(60));
        verify(walletService).holdFunds(eq(WALLET_ID), anyLong(), eq(CUSTOMER_ID),
                eq(new BigDecimal("352.50")), anyString());
        verify(walletService, never()).captureHold(any(), any(), any(), any(), any(), any());
        verify(walletService, never()).releaseHold(any(), any(), any(), any(), any());
        verify(domainEventPublisher).publish(any(PaymentUnknownEvent.class));
    }

    @Test
    void pay_TopUpNetAccepted_RemainsSentToBillerWithFundsHeldAwaitingCallback() {
        Biller topUpNet = billerOf(TOPUPNET_ID, "TOPUPNET", "TopUpNet", ProcessingMode.ASYNC_CALLBACK);
        BillerService service = serviceOf(TOPUPNET_SERVICE_ID, topUpNet, "Mobile Top-Up");
        BillInquiry inquiry = inquiryOf(54L, CUSTOMER_ID, TOPUPNET_ID, TOPUPNET_SERVICE_ID,
                new BigDecimal("50.00"), new BigDecimal("1.00"), NOW.plusSeconds(300));
        stubPayPrerequisites(topUpNet, service, inquiry, VerificationLevel.BASIC, BigDecimal.ZERO);

        when(billerGatewayService.pay(any(BillerPaymentRequest.class))).thenReturn(
                new BillerPaymentResponse(
                        "TOPUPNET", "PAY-REF", null, BillerResult.ACCEPTED,
                        null, null, "{\"status\":\"accepted\"}", NOW
                )
        );

        PaymentResponse resp = paymentService.pay(CUSTOMER_ID, "idem-tun-1", new CreatePaymentRequest(54L, null));

        assertThat(resp.state()).isEqualTo(PaymentStatus.SENT_TO_BILLER);
        verify(walletService).holdFunds(eq(WALLET_ID), anyLong(), eq(CUSTOMER_ID),
                eq(new BigDecimal("51.00")), anyString());
        verify(walletService, never()).captureHold(any(), any(), any(), any(), any(), any());
        verify(walletService, never()).releaseHold(any(), any(), any(), any(), any());
        verify(domainEventPublisher, never()).publish(any(PaymentCompletedEvent.class));
    }

    // =========================================================================
    // Idempotency (FR-10, Hard Case #1, OQ-23/24) & Inquiry Validation (OQ-21/22)
    // =========================================================================

    @Test
    void pay_SameIdempotencyKeyAndSamePayload_ReplaysOriginalResultWithZeroExtraCharges() {
        Biller electroCo = billerOf(ELECTROCO_ID, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService service = serviceOf(ELECTROCO_SERVICE_ID, electroCo, "Electricity Bill Payment");
        BillInquiry inquiry = inquiryOf(50L, CUSTOMER_ID, ELECTROCO_ID, ELECTROCO_SERVICE_ID,
                new BigDecimal("350.00"), new BigDecimal("2.50"), NOW.plusSeconds(300));
        List<IdempotencyRecord> stored = new ArrayList<>();

        when(idempotencyRecordRepository.findByCustomerIdAndIdempotencyKey(CUSTOMER_ID, "idem-replay-1"))
                .thenAnswer(inv -> stored.stream().findFirst());
        when(idempotencyRecordRepository.save(any(IdempotencyRecord.class))).thenAnswer(inv -> {
            IdempotencyRecord rec = inv.getArgument(0);
            stored.clear();
            stored.add(rec);
            return rec;
        });

        stubPayPrerequisitesWithoutIdempotency(electroCo, service, inquiry, VerificationLevel.BASIC, BigDecimal.ZERO);
        when(billerGatewayService.pay(any(BillerPaymentRequest.class))).thenReturn(
                new BillerPaymentResponse(
                        "ELECTROCO", "PAY-REF", "ELC-000001", BillerResult.SUCCESS,
                        null, null, "{}", NOW
                )
        );

        PaymentResponse first = paymentService.pay(CUSTOMER_ID, "idem-replay-1", new CreatePaymentRequest(50L, null));
        PaymentResponse second = paymentService.pay(CUSTOMER_ID, "idem-replay-1", new CreatePaymentRequest(50L, null));

        assertThat(second.reference()).isEqualTo(first.reference());
        assertThat(second.state()).isEqualTo(PaymentStatus.COMPLETED);
        verify(walletService, times(1)).holdFunds(any(), any(), any(), any(), any());
        verify(walletService, times(1)).captureHold(any(), any(), any(), any(), any(), any());
        verify(billerGatewayService, times(1)).pay(any());
    }

    @Test
    void pay_SameIdempotencyKeyDifferentPayload_Throws409Conflict_HardCase1() {
        IdempotencyRecord existing = IdempotencyRecord.builder()
                .id(1L)
                .customerId(CUSTOMER_ID)
                .idempotencyKey("idem-conflict")
                .payloadHash("different-payload-hash")
                .paymentId(999L)
                .build();
        when(idempotencyRecordRepository.findByCustomerIdAndIdempotencyKey(CUSTOMER_ID, "idem-conflict"))
                .thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> paymentService.pay(CUSTOMER_ID, "idem-conflict", new CreatePaymentRequest(50L, null)))
                .isInstanceOf(BusinessConflictException.class);

        verify(walletService, never()).holdFunds(any(), any(), any(), any(), any());
        verify(billerGatewayService, never()).pay(any());
    }

    @Test
    void pay_ConcurrentDuplicateIdempotencyKey_ChargesAndDispatchesExactlyOnce() throws Exception {
        Biller electroCo = billerOf(ELECTROCO_ID, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService service = serviceOf(ELECTROCO_SERVICE_ID, electroCo, "Electricity Bill Payment");
        BillInquiry inquiry = inquiryOf(50L, CUSTOMER_ID, ELECTROCO_ID, ELECTROCO_SERVICE_ID,
                new BigDecimal("350.00"), new BigDecimal("2.50"), NOW.plusSeconds(300));
        List<IdempotencyRecord> stored = new CopyOnWriteArrayList<>();

        when(idempotencyRecordRepository.findByCustomerIdAndIdempotencyKey(CUSTOMER_ID, "idem-conc"))
                .thenAnswer(inv -> stored.stream().findFirst());
        when(idempotencyRecordRepository.save(any(IdempotencyRecord.class))).thenAnswer(inv -> {
            IdempotencyRecord rec = inv.getArgument(0);
            stored.clear();
            stored.add(rec);
            return rec;
        });

        stubPayPrerequisitesWithoutIdempotency(electroCo, service, inquiry, VerificationLevel.BASIC, BigDecimal.ZERO);
        when(billerGatewayService.pay(any(BillerPaymentRequest.class))).thenReturn(
                new BillerPaymentResponse(
                        "ELECTROCO", "PAY-REF", "ELC-CONC", BillerResult.SUCCESS,
                        null, null, "{}", NOW
                )
        );

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch gate = new CountDownLatch(1);
            Future<PaymentResponse> f1 = pool.submit(() -> {
                gate.await(2, TimeUnit.SECONDS);
                return paymentService.pay(CUSTOMER_ID, "idem-conc", new CreatePaymentRequest(50L, null));
            });
            Future<PaymentResponse> f2 = pool.submit(() -> {
                gate.await(2, TimeUnit.SECONDS);
                return paymentService.pay(CUSTOMER_ID, "idem-conc", new CreatePaymentRequest(50L, null));
            });
            gate.countDown();

            PaymentResponse r1 = f1.get(5, TimeUnit.SECONDS);
            PaymentResponse r2 = f2.get(5, TimeUnit.SECONDS);

            assertThat(r1.reference()).isEqualTo(r2.reference());
            verify(walletService, times(1)).holdFunds(any(), any(), any(), any(), any());
            verify(billerGatewayService, times(1)).pay(any());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void pay_ExpiredInquiryOrPartialAmount_RejectsWith400AndZeroFundsHeld() {
        BillInquiry expired = inquiryOf(60L, CUSTOMER_ID, ELECTROCO_ID, ELECTROCO_SERVICE_ID,
                new BigDecimal("350.00"), new BigDecimal("2.50"), NOW.minusSeconds(1));
        when(idempotencyRecordRepository.findByCustomerIdAndIdempotencyKey(any(), any())).thenReturn(Optional.empty());
        when(billInquiryRepository.findById(60L)).thenReturn(Optional.of(expired));

        assertThatThrownBy(() -> paymentService.pay(CUSTOMER_ID, "idem-exp", new CreatePaymentRequest(60L, null)))
                .isInstanceOf(InvalidRequestException.class);

        BillInquiry valid = inquiryOf(61L, CUSTOMER_ID, ELECTROCO_ID, ELECTROCO_SERVICE_ID,
                new BigDecimal("350.00"), new BigDecimal("2.50"), NOW.plusSeconds(300));
        when(billInquiryRepository.findById(61L)).thenReturn(Optional.of(valid));

        assertThatThrownBy(() -> paymentService.pay(
                CUSTOMER_ID, "idem-partial", new CreatePaymentRequest(61L, new BigDecimal("100.00"))
        )).isInstanceOf(InvalidRequestException.class);

        verify(walletService, never()).holdFunds(any(), any(), any(), any(), any());
    }

    // =========================================================================
    // Mandatory FR-18 Limits (Single + Daily Basic/Verified) & Insufficient Funds
    // =========================================================================

    @Test
    void pay_TotalAmountBelowSingleMinOrAboveSingleMax_TransitionsRejectedWithZeroFundsHeld() {
        Biller electroCo = billerOf(ELECTROCO_ID, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService service = serviceOf(ELECTROCO_SERVICE_ID, electroCo, "Electricity Bill Payment");
        BillInquiry tooSmall = inquiryOf(70L, CUSTOMER_ID, ELECTROCO_ID, ELECTROCO_SERVICE_ID,
                new BigDecimal("3.00"), new BigDecimal("1.99"), NOW.plusSeconds(300));
        stubPayPrerequisites(electroCo, service, tooSmall, VerificationLevel.BASIC, BigDecimal.ZERO);

        assertThatThrownBy(() -> paymentService.pay(CUSTOMER_ID, "idem-min", new CreatePaymentRequest(70L, null)))
                .isInstanceOf(PaymentLimitExceededException.class);

        verify(walletService, never()).holdFunds(any(), any(), any(), any(), any());
        verify(billerGatewayService, never()).pay(any());

        ArgumentCaptor<PaymentTransition> transCaptor = ArgumentCaptor.forClass(PaymentTransition.class);
        verify(paymentTransitionRepository).save(transCaptor.capture());
        assertThat(transCaptor.getValue().getFromState()).isEqualTo(PaymentStatus.INITIATED);
        assertThat(transCaptor.getValue().getToState()).isEqualTo(PaymentStatus.REJECTED);
    }

    @Test
    void pay_BasicDailyLimitExceeded_TransitionsRejectedWithZeroFundsHeld() {
        Biller electroCo = billerOf(ELECTROCO_ID, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService service = serviceOf(ELECTROCO_SERVICE_ID, electroCo, "Electricity Bill Payment");
        BillInquiry inquiry = inquiryOf(71L, CUSTOMER_ID, ELECTROCO_ID, ELECTROCO_SERVICE_ID,
                new BigDecimal("250.00"), new BigDecimal("2.50"), NOW.plusSeconds(300));
        // Already spent 4800.00 today -> 4800.00 + 252.50 = 5052.50 > 5000.00 Basic daily limit
        stubPayPrerequisites(electroCo, service, inquiry, VerificationLevel.BASIC, new BigDecimal("4800.00"));

        assertThatThrownBy(() -> paymentService.pay(CUSTOMER_ID, "idem-daily-basic", new CreatePaymentRequest(71L, null)))
                .isInstanceOf(PaymentLimitExceededException.class);

        verify(walletService, never()).holdFunds(any(), any(), any(), any(), any());
        verify(billerGatewayService, never()).pay(any());
    }

    @Test
    void pay_VerifiedCustomerWithin30kDailyLimit_Succeeds() {
        Biller electroCo = billerOf(ELECTROCO_ID, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService service = serviceOf(ELECTROCO_SERVICE_ID, electroCo, "Electricity Bill Payment");
        BillInquiry inquiry = inquiryOf(72L, CUSTOMER_ID, ELECTROCO_ID, ELECTROCO_SERVICE_ID,
                new BigDecimal("4997.50"), new BigDecimal("2.50"), NOW.plusSeconds(300));
        // Already spent 6000.00 today -> 6000 + 5000 = 11000 <= 30000 Verified limit
        stubPayPrerequisites(electroCo, service, inquiry, VerificationLevel.VERIFIED, new BigDecimal("6000.00"));
        when(billerGatewayService.pay(any())).thenReturn(
                new BillerPaymentResponse("ELECTROCO", "PAY-V", "ELC-V1", BillerResult.SUCCESS, null, null, "{}", NOW)
        );

        PaymentResponse resp = paymentService.pay(
                CUSTOMER_ID, "idem-verified-ok", new CreatePaymentRequest(72L, null)
        );

        assertThat(resp.state()).isEqualTo(PaymentStatus.COMPLETED);
    }

    @Test
    void pay_InsufficientWalletBalance_TransitionsInitiatedToRejectedAndSkipsBiller() {
        Biller electroCo = billerOf(ELECTROCO_ID, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService service = serviceOf(ELECTROCO_SERVICE_ID, electroCo, "Electricity Bill Payment");
        BillInquiry inquiry = inquiryOf(73L, CUSTOMER_ID, ELECTROCO_ID, ELECTROCO_SERVICE_ID,
                new BigDecimal("350.00"), new BigDecimal("2.50"), NOW.plusSeconds(300));
        stubPayPrerequisites(electroCo, service, inquiry, VerificationLevel.BASIC, BigDecimal.ZERO);

        doThrow(new InsufficientFundsException("Insufficient available balance"))
                .when(walletService).holdFunds(any(), any(), any(), any(), any());

        assertThatThrownBy(() -> paymentService.pay(CUSTOMER_ID, "idem-insuff", new CreatePaymentRequest(73L, null)))
                .isInstanceOf(InsufficientFundsException.class);

        verify(billerGatewayService, never()).pay(any());
        ArgumentCaptor<PaymentTransition> transCaptor = ArgumentCaptor.forClass(PaymentTransition.class);
        verify(paymentTransitionRepository).save(transCaptor.capture());
        assertThat(transCaptor.getValue().getFromState()).isEqualTo(PaymentStatus.INITIATED);
        assertThat(transCaptor.getValue().getToState()).isEqualTo(PaymentStatus.REJECTED);
    }

    // =========================================================================
    // Customer History, Support Search (FR-20), Callback/Recon Hooks
    // =========================================================================

    @Test
    void getCustomerPayments_Paginated_ReturnsReverseChronologicalPage() {
        Payment p = Payment.builder()
                .id(10L)
                .reference("PAY-HIST-1")
                .customerId(CUSTOMER_ID)
                .billerId(ELECTROCO_ID)
                .serviceId(ELECTROCO_SERVICE_ID)
                .billAmount(new BigDecimal("350.00"))
                .serviceFee(new BigDecimal("2.50"))
                .totalAmount(new BigDecimal("352.50"))
                .state(PaymentStatus.COMPLETED)
                .createdAt(NOW)
                .build();
        when(paymentRepository.findByCustomerIdOrderByCreatedAtDesc(CUSTOMER_ID, PageRequest.of(0, 20)))
                .thenReturn(new PageImpl<>(List.of(p), PageRequest.of(0, 20), 1));

        PagedPaymentResponse resp = paymentService.getCustomerPayments(CUSTOMER_ID, 0, 20);

        assertThat(resp.content()).hasSize(1);
        assertThat(resp.content().get(0).reference()).isEqualTo("PAY-HIST-1");
        assertThat(resp.totalElements()).isEqualTo(1L);
    }

    @Test
    void getSupportPaymentDetails_ExistingReference_ReturnsPaymentTimelineSanitizedAndLedgerEntries() {
        Payment p = Payment.builder()
                .id(99L)
                .reference("PAY-SUP-1")
                .customerId(CUSTOMER_ID)
                .billerId(ELECTROCO_ID)
                .serviceId(ELECTROCO_SERVICE_ID)
                .billAmount(new BigDecimal("350.00"))
                .serviceFee(new BigDecimal("2.50"))
                .totalAmount(new BigDecimal("352.50"))
                .state(PaymentStatus.COMPLETED)
                .createdAt(NOW)
                .build();
        PaymentTransition transition = PaymentTransition.builder()
                .id(1L)
                .payment(p)
                .fromState(PaymentStatus.SENT_TO_BILLER)
                .toState(PaymentStatus.COMPLETED)
                .event("PAYMENT_STATE_TRANSITION")
                .reason("Confirmed")
                .billerResponse("{\"status\":\"SUCCESS\",\"apiKey\":\"raw-secret-key\"}")
                .transitionedAt(NOW)
                .build();
        LedgerEntry ledgerEntry = LedgerEntry.builder()
                .id(500L)
                .walletId(WALLET_ID)
                .paymentId(99L)
                .entryType(TransactionType.HOLD)
                .balanceType(BalanceBucket.AVAILABLE)
                .amount(new BigDecimal("-352.50"))
                .reason("Hold funds")
                .createdAt(NOW)
                .build();

        when(paymentRepository.findByReference("PAY-SUP-1")).thenReturn(Optional.of(p));
        when(paymentTransitionRepository.findByPaymentOrderByTransitionedAtAsc(p)).thenReturn(List.of(transition));
        when(walletService.getLedgerEntriesByPaymentId(99L)).thenReturn(List.of(ledgerEntry));

        SupportPaymentDetailResponse detail = paymentService.getSupportPaymentDetails("PAY-SUP-1");

        assertThat(detail.payment().reference()).isEqualTo("PAY-SUP-1");
        assertThat(detail.transitions()).hasSize(1);
        assertThat(detail.transitions().get(0).billerResponse())
                .doesNotContain("raw-secret-key")
                .contains("***MASKED***");
        assertThat(detail.ledgerEntries()).hasSize(1);
        assertThat(detail.ledgerEntries().get(0).entryId()).isEqualTo(500L);
    }

    @Test
    void getSupportPaymentDetails_UnknownReference_Throws404ResourceNotFound() {
        when(paymentRepository.findByReference("PAY-NOPE")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> paymentService.getSupportPaymentDetails("PAY-NOPE"))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void resolveFromCallbackOrRecon_SentToBillerSuccess_CapturesCompletesAndPublishesEvent() {
        Payment p = Payment.builder()
                .id(200L)
                .reference("PAY-CB-1")
                .customerId(CUSTOMER_ID)
                .fundingWalletId(WALLET_ID)
                .billerId(TOPUPNET_ID)
                .serviceId(TOPUPNET_SERVICE_ID)
                .billAmount(new BigDecimal("50.00"))
                .serviceFee(new BigDecimal("1.00"))
                .totalAmount(new BigDecimal("51.00"))
                .state(PaymentStatus.SENT_TO_BILLER)
                .createdAt(NOW)
                .build();
        when(paymentRepository.findByReference("PAY-CB-1")).thenReturn(Optional.of(p));
        when(walletService.getCustomerProfile(CUSTOMER_ID)).thenReturn(profileOf(VerificationLevel.BASIC));
        when(billerRepository.findById(TOPUPNET_ID))
                .thenReturn(Optional.of(billerOf(TOPUPNET_ID, "TOPUPNET", "TopUpNet", ProcessingMode.ASYNC_CALLBACK)));

        PaymentResponse resp = paymentService.resolveFromCallbackOrRecon(
                "PAY-CB-1", BillerResult.SUCCESS, "TopUpNet confirmed callback", "TUN-000001", "{\"status\":\"success\"}"
        );

        assertThat(resp.state()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(resp.billerReference()).isEqualTo("TUN-000001");
        verify(walletService).captureHold(eq(WALLET_ID), eq(200L), eq(CUSTOMER_ID),
                eq(new BigDecimal("51.00")), eq(new BigDecimal("1.00")), anyString());
        verify(domainEventPublisher).publish(any(PaymentCompletedEvent.class));
    }

    @Test
    void resolveFromCallbackOrRecon_UnknownFailed_ReleasesHoldRefundsAndPublishesFailedEvent() {
        Payment p = Payment.builder()
                .id(201L)
                .reference("PAY-REC-1")
                .customerId(CUSTOMER_ID)
                .fundingWalletId(WALLET_ID)
                .billerId(ELECTROCO_ID)
                .serviceId(ELECTROCO_SERVICE_ID)
                .billAmount(new BigDecimal("100.00"))
                .serviceFee(new BigDecimal("2.50"))
                .totalAmount(new BigDecimal("102.50"))
                .state(PaymentStatus.UNKNOWN)
                .createdAt(NOW)
                .build();
        when(paymentRepository.findByReference("PAY-REC-1")).thenReturn(Optional.of(p));
        when(walletService.getCustomerProfile(CUSTOMER_ID)).thenReturn(profileOf(VerificationLevel.BASIC));
        when(billerRepository.findById(ELECTROCO_ID))
                .thenReturn(Optional.of(billerOf(ELECTROCO_ID, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC)));

        PaymentResponse resp = paymentService.resolveFromCallbackOrRecon(
                "PAY-REC-1", BillerResult.FAILED, "Missing from nightly settlement file"
        );

        assertThat(resp.state()).isEqualTo(PaymentStatus.REFUNDED);
        verify(walletService).releaseHold(eq(WALLET_ID), eq(201L), eq(CUSTOMER_ID),
                eq(new BigDecimal("102.50")), anyString());
        verify(domainEventPublisher).publish(any(PaymentFailedEvent.class));
    }

    @Test
    void resolveFromCallbackOrRecon_AlreadyCompletedTerminalState_IgnoresLateCallback_Oq32() {
        Payment completed = Payment.builder()
                .id(202L)
                .reference("PAY-DONE")
                .customerId(CUSTOMER_ID)
                .fundingWalletId(WALLET_ID)
                .billerId(TOPUPNET_ID)
                .serviceId(TOPUPNET_SERVICE_ID)
                .billAmount(new BigDecimal("50.00"))
                .serviceFee(new BigDecimal("1.00"))
                .totalAmount(new BigDecimal("51.00"))
                .state(PaymentStatus.COMPLETED)
                .createdAt(NOW)
                .build();
        when(paymentRepository.findByReference("PAY-DONE")).thenReturn(Optional.of(completed));

        PaymentResponse resp = paymentService.resolveFromCallbackOrRecon(
                "PAY-DONE", BillerResult.FAILED, "Conflicting late callback"
        );

        assertThat(resp.state()).isEqualTo(PaymentStatus.COMPLETED);
        verify(walletService, never()).releaseHold(any(), any(), any(), any(), any());
        verify(walletService, never()).captureHold(any(), any(), any(), any(), any(), any());
        verify(domainEventPublisher, never()).publish(any(PaymentFailedEvent.class));
    }

    @Test
    void billerResultEventListener_ForwardsNormalizedCallbackEventToPaymentService() {
        PaymentService mockPaymentService = org.mockito.Mockito.mock(PaymentService.class);
        BillerResultEventListener listener = new BillerResultEventListener(mockPaymentService);
        BillerResultReceived event = new BillerResultReceived(
                "TOPUPNET", "PAY-EVT-1", "TUN-0001", "TUN-EVT-1",
                BillerResult.SUCCESS, new BigDecimal("50.00"), "EGP", null, "{}", NOW
        );

        listener.onBillerResultReceived(event);

        verify(mockPaymentService).resolveFromCallbackOrRecon(
                "PAY-EVT-1", BillerResult.SUCCESS, null, "TUN-0001", "{}"
        );
    }

    @Test
    void findPaymentsForDate_QueriesCairoBusinessDayWindow() {
        LocalDate businessDate = LocalDate.of(2026, 12, 16);
        // Africa/Cairo is UTC+2 in December -> 2026-12-15T22:00:00Z to 2026-12-16T22:00:00Z
        Instant expectedFrom = Instant.parse("2026-12-15T22:00:00Z");
        Instant expectedTo = Instant.parse("2026-12-16T22:00:00Z");
        Payment p = Payment.builder()
                .id(300L)
                .reference("PAY-DAY-1")
                .customerId(CUSTOMER_ID)
                .billerId(ELECTROCO_ID)
                .serviceId(ELECTROCO_SERVICE_ID)
                .billAmount(new BigDecimal("100.00"))
                .serviceFee(new BigDecimal("2.50"))
                .totalAmount(new BigDecimal("102.50"))
                .state(PaymentStatus.COMPLETED)
                .createdAt(NOW)
                .build();
        when(paymentRepository.findByBillerIdAndCreatedAtRange(ELECTROCO_ID, expectedFrom, expectedTo))
                .thenReturn(List.of(p));

        List<PaymentResponse> result = paymentService.findPaymentsForDate(ELECTROCO_ID, businessDate);

        assertThat(result).hasSize(1);
        assertThat(result.get(0).reference()).isEqualTo("PAY-DAY-1");
    }

    @Test
    void createInquiry_ServiceBelongsToDifferentBiller_ThrowsInvalidRequest() {
        Biller electroCo = billerOf(ELECTROCO_ID, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        Biller aquaCo = billerOf(AQUACO_ID, "AQUACO", "AquaCo", ProcessingMode.SYNC);
        BillerService aquaService = serviceOf(AQUACO_SERVICE_ID, aquaCo, "Water Bill");

        when(catalogService.getActiveBiller(ELECTROCO_ID)).thenReturn(electroCo);
        when(catalogService.getActiveService(AQUACO_SERVICE_ID)).thenReturn(aquaService);

        assertThatThrownBy(() -> paymentService.createInquiry(
                CUSTOMER_ID,
                new CreateInquiryRequest(ELECTROCO_ID, AQUACO_SERVICE_ID, Map.of("meterNumber", "10000001"), null)
        )).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("does not belong to biller");
        verify(billerGatewayService, never()).inquire(any());
    }

    @Test
    void createInquiry_TopUpNetMissingAmount_ThrowsInvalidRequest() {
        Biller topUpNet = billerOf(TOPUPNET_ID, "TOPUPNET", "TopUpNet", ProcessingMode.ASYNC_CALLBACK);
        BillerService topUpService = serviceOf(TOPUPNET_SERVICE_ID, topUpNet, "Mobile Recharge");

        when(catalogService.getActiveBiller(TOPUPNET_ID)).thenReturn(topUpNet);
        when(catalogService.getActiveService(TOPUPNET_SERVICE_ID)).thenReturn(topUpService);
        when(billerGatewayService.inquire(any(BillerInquiryRequest.class))).thenReturn(
                new BillerInquiryResponse("TOPUPNET", "01012345678", null, null, "EGP", null, "READY", "{}")
        );

        assertThatThrownBy(() -> paymentService.createInquiry(
                CUSTOMER_ID,
                new CreateInquiryRequest(TOPUPNET_ID, TOPUPNET_SERVICE_ID, Map.of("mobileNumber", "01012345678"), null)
        )).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("positive amount is required");
    }

    @Test
    void createInquiry_PostpaidZeroDueAmount_ThrowsInvalidRequest() {
        Biller electroCo = billerOf(ELECTROCO_ID, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService service = serviceOf(ELECTROCO_SERVICE_ID, electroCo, "Electricity Bill");

        when(catalogService.getActiveBiller(ELECTROCO_ID)).thenReturn(electroCo);
        when(catalogService.getActiveService(ELECTROCO_SERVICE_ID)).thenReturn(service);
        when(billerGatewayService.inquire(any(BillerInquiryRequest.class))).thenReturn(
                new BillerInquiryResponse(
                        "ELECTROCO", "10000001", "Paid Customer", BigDecimal.ZERO, "EGP", "2026-12", "PAID", "{}"
                )
        );

        assertThatThrownBy(() -> paymentService.createInquiry(
                CUSTOMER_ID,
                new CreateInquiryRequest(ELECTROCO_ID, ELECTROCO_SERVICE_ID, Map.of("meterNumber", "10000001"), null)
        )).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("No payable balance due");
    }

    @Test
    void createInquiry_PostpaidMismatchedRequestedAmount_ThrowsInvalidRequest() {
        Biller electroCo = billerOf(ELECTROCO_ID, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService service = serviceOf(ELECTROCO_SERVICE_ID, electroCo, "Electricity Bill");

        when(catalogService.getActiveBiller(ELECTROCO_ID)).thenReturn(electroCo);
        when(catalogService.getActiveService(ELECTROCO_SERVICE_ID)).thenReturn(service);
        when(billerGatewayService.inquire(any(BillerInquiryRequest.class))).thenReturn(
                new BillerInquiryResponse(
                        "ELECTROCO", "10000001", "Ahmed", new BigDecimal("250.00"), "EGP", "2026-12", "UNPAID", "{}"
                )
        );

        assertThatThrownBy(() -> paymentService.createInquiry(
                CUSTOMER_ID,
                new CreateInquiryRequest(
                        ELECTROCO_ID, ELECTROCO_SERVICE_ID, Map.of("meterNumber", "10000001"), new BigDecimal("100.00")
                )
        )).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("match exact billed amount");
    }

    @Test
    void getInquiry_Owner_ReturnsQuote() {
        Biller electroCo = billerOf(ELECTROCO_ID, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService service = serviceOf(ELECTROCO_SERVICE_ID, electroCo, "Electricity Bill");
        BillInquiry inquiry = inquiryOf(
                55L, CUSTOMER_ID, ELECTROCO_ID, ELECTROCO_SERVICE_ID,
                new BigDecimal("150.00"), new BigDecimal("2.50"), NOW.plusSeconds(300)
        );
        when(billInquiryRepository.findById(55L)).thenReturn(Optional.of(inquiry));
        when(billerRepository.findById(ELECTROCO_ID)).thenReturn(Optional.of(electroCo));
        when(billerServiceRepository.findById(ELECTROCO_SERVICE_ID)).thenReturn(Optional.of(service));

        BillInquiryResponse resp = paymentService.getInquiry(CUSTOMER_ID, 55L);

        assertThat(resp.inquiryId()).isEqualTo(55L);
        assertThat(resp.billerCode()).isEqualTo("ELECTROCO");
        assertThat(resp.billAmount()).isEqualByComparingTo("150.00");
        assertThat(resp.serviceFee()).isEqualByComparingTo("2.50");
        assertThat(resp.totalAmount()).isEqualByComparingTo("152.50");
    }

    @Test
    void getInquiry_NotFound_Throws404() {
        when(billInquiryRepository.findById(999L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> paymentService.getInquiry(CUSTOMER_ID, 999L))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void pay_AboveSinglePaymentMax_TransitionsRejectedWithZeroFundsHeld() {
        Biller electroCo = billerOf(ELECTROCO_ID, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService service = serviceOf(ELECTROCO_SERVICE_ID, electroCo, "Electricity Bill");
        BillInquiry inquiry = inquiryOf(
                60L, CUSTOMER_ID, ELECTROCO_ID, ELECTROCO_SERVICE_ID,
                new BigDecimal("9999.00"), new BigDecimal("1.01"), NOW.plusSeconds(200)
        ); // total = 10000.01 > 10000.00 max
        stubPayPrerequisites(electroCo, service, inquiry, VerificationLevel.VERIFIED, BigDecimal.ZERO);

        List<PaymentTransition> transitions = new ArrayList<>();
        when(paymentTransitionRepository.save(any(PaymentTransition.class))).thenAnswer(inv -> {
            PaymentTransition t = inv.getArgument(0);
            transitions.add(t);
            return t;
        });

        assertThatThrownBy(() -> paymentService.pay(CUSTOMER_ID, "idem-above-max", new CreatePaymentRequest(60L, null)))
                .isInstanceOf(PaymentLimitExceededException.class)
                .hasMessageContaining("10000.00");

        verify(walletService, never()).holdFunds(any(), any(), any(), any(), any());
        verify(billerGatewayService, never()).pay(any());
        assertThat(transitions).extracting(PaymentTransition::getToState)
                .containsExactly(PaymentStatus.REJECTED);
    }

    @Test
    void pay_AtExactInclusiveSingleMinAndDailyLimitBounds_Succeeds() {
        Biller electroCo = billerOf(ELECTROCO_ID, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService service = serviceOf(ELECTROCO_SERVICE_ID, electroCo, "Electricity Bill");
        BillInquiry inquiry = inquiryOf(
                61L, CUSTOMER_ID, ELECTROCO_ID, ELECTROCO_SERVICE_ID,
                new BigDecimal("4.00"), new BigDecimal("1.00"), NOW.plusSeconds(200)
        ); // total = 5.00 exact min; used today = 4995.00 -> total today = 5000.00 exact Basic limit
        stubPayPrerequisites(electroCo, service, inquiry, VerificationLevel.BASIC, new BigDecimal("4995.00"));

        when(billerGatewayService.pay(any(BillerPaymentRequest.class))).thenAnswer(inv -> {
            BillerPaymentRequest req = inv.getArgument(0);
            return new BillerPaymentResponse(
                    "ELECTROCO", req.paymentReference(), "EC-BOUND",
                    BillerResult.SUCCESS, null, null, "{\"status\":\"paid\"}", NOW
            );
        });

        PaymentResponse resp = paymentService.pay(CUSTOMER_ID, "idem-exact-bound", new CreatePaymentRequest(61L, null));

        assertThat(resp.state()).isEqualTo(PaymentStatus.COMPLETED);
        verify(walletService, times(1)).holdFunds(any(), any(), eq(CUSTOMER_ID), eq(new BigDecimal("5.00")), any());
        verify(walletService, times(1)).captureHold(
                any(), any(), eq(CUSTOMER_ID), eq(new BigDecimal("5.00")), eq(new BigDecimal("1.00")), any()
        );
    }

    @Test
    void pay_BlockedCustomer_ThrowsAccessDeniedWithoutHoldingFunds() {
        Biller electroCo = billerOf(ELECTROCO_ID, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService service = serviceOf(ELECTROCO_SERVICE_ID, electroCo, "Electricity Bill");
        BillInquiry inquiry = inquiryOf(
                62L, CUSTOMER_ID, ELECTROCO_ID, ELECTROCO_SERVICE_ID,
                new BigDecimal("100.00"), new BigDecimal("2.50"), NOW.plusSeconds(200)
        );
        when(idempotencyRecordRepository.findByCustomerIdAndIdempotencyKey(CUSTOMER_ID, "idem-blocked"))
                .thenReturn(Optional.empty());
        when(billInquiryRepository.findById(62L)).thenReturn(Optional.of(inquiry));
        when(catalogService.getActiveBiller(ELECTROCO_ID)).thenReturn(electroCo);
        when(catalogService.getActiveService(ELECTROCO_SERVICE_ID)).thenReturn(service);
        when(walletService.getCustomerProfile(CUSTOMER_ID)).thenReturn(new CustomerProfileDto(
                CUSTOMER_ID, WALLET_ID, "Blocked User", "01012345678", "blocked@example.com",
                PreferredLanguage.EN, AccountStatus.BLOCKED, VerificationLevel.BASIC, true, null
        ));

        assertThatThrownBy(() -> paymentService.pay(CUSTOMER_ID, "idem-blocked", new CreatePaymentRequest(62L, null)))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("blocked");
        verify(walletService, never()).holdFunds(any(), any(), any(), any(), any());
        verify(billerGatewayService, never()).pay(any());
    }

    @Test
    void pay_CrossCustomerInquiry_ThrowsAccessDenied() {
        BillInquiry otherInquiry = inquiryOf(
                63L, OTHER_CUSTOMER_ID, ELECTROCO_ID, ELECTROCO_SERVICE_ID,
                new BigDecimal("100.00"), new BigDecimal("2.50"), NOW.plusSeconds(200)
        );
        when(idempotencyRecordRepository.findByCustomerIdAndIdempotencyKey(CUSTOMER_ID, "idem-cross"))
                .thenReturn(Optional.empty());
        when(billInquiryRepository.findById(63L)).thenReturn(Optional.of(otherInquiry));

        assertThatThrownBy(() -> paymentService.pay(CUSTOMER_ID, "idem-cross", new CreatePaymentRequest(63L, null)))
                .isInstanceOf(AccessDeniedException.class);
        verify(walletService, never()).holdFunds(any(), any(), any(), any(), any());
    }

    @Test
    void pay_ReplayPreviouslyRejectedLimitKey_ReplaysLimitExceptionWithZeroNewPayments() {
        Biller electroCo = billerOf(ELECTROCO_ID, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService service = serviceOf(ELECTROCO_SERVICE_ID, electroCo, "Electricity Bill");
        BillInquiry inquiry = inquiryOf(
                64L, CUSTOMER_ID, ELECTROCO_ID, ELECTROCO_SERVICE_ID,
                new BigDecimal("2.00"), new BigDecimal("1.00"), NOW.plusSeconds(200)
        ); // total = 3.00 < 5.00 min
        stubPayPrerequisitesWithoutIdempotency(electroCo, service, inquiry, VerificationLevel.BASIC, BigDecimal.ZERO);

        List<IdempotencyRecord> storedRecords = new ArrayList<>();
        when(idempotencyRecordRepository.findByCustomerIdAndIdempotencyKey(CUSTOMER_ID, "idem-rej-replay"))
                .thenAnswer(inv -> storedRecords.stream().findFirst());
        when(idempotencyRecordRepository.save(any(IdempotencyRecord.class))).thenAnswer(inv -> {
            IdempotencyRecord rec = inv.getArgument(0);
            if (rec.getId() == null) {
                rec.setId(idSeq.incrementAndGet());
            }
            storedRecords.removeIf(r -> r.getId().equals(rec.getId()));
            storedRecords.add(rec);
            return rec;
        });

        assertThatThrownBy(() -> paymentService.pay(
                CUSTOMER_ID, "idem-rej-replay", new CreatePaymentRequest(64L, null)
        )).isInstanceOf(PaymentLimitExceededException.class);

        // Second call with identical key + payload must replay 422 without saving another Payment
        assertThatThrownBy(() -> paymentService.pay(
                CUSTOMER_ID, "idem-rej-replay", new CreatePaymentRequest(64L, null)
        )).isInstanceOf(PaymentLimitExceededException.class);

        verify(paymentRepository, times(2)).save(any(Payment.class)); // 1 initial + 1 REJECTED transition only
        verify(walletService, never()).holdFunds(any(), any(), any(), any(), any());
    }

    @Test
    void pay_IdempotencyKeyExceeds100Chars_ThrowsInvalidRequest() {
        String tooLongKey = "k".repeat(101);
        assertThatThrownBy(() -> paymentService.pay(CUSTOMER_ID, tooLongKey, new CreatePaymentRequest(1L, null)))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("100");
    }

    @Test
    void resolveFromCallbackOrRecon_ConcurrentCallbackAndReconciliation_CapturesExactlyOnce() throws Exception {
        Payment pending = Payment.builder()
                .id(777L)
                .reference("PAY-RACE-1")
                .customerId(CUSTOMER_ID)
                .fundingWalletId(WALLET_ID)
                .billerId(TOPUPNET_ID)
                .serviceId(TOPUPNET_SERVICE_ID)
                .inputValues(Map.of("mobileNumber", "01012345678"))
                .billAmount(new BigDecimal("50.00"))
                .serviceFee(new BigDecimal("1.00"))
                .totalAmount(new BigDecimal("51.00"))
                .state(PaymentStatus.SENT_TO_BILLER)
                .createdAt(NOW)
                .build();
        Biller topUpNet = billerOf(TOPUPNET_ID, "TOPUPNET", "TopUpNet", ProcessingMode.ASYNC_CALLBACK);

        when(paymentRepository.findByReference("PAY-RACE-1")).thenReturn(Optional.of(pending));
        when(walletService.getCustomerProfile(CUSTOMER_ID)).thenReturn(profileOf(VerificationLevel.BASIC));
        when(billerRepository.findById(TOPUPNET_ID)).thenReturn(Optional.of(topUpNet));

        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch ready = new CountDownLatch(4);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<PaymentResponse>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < 4; i++) {
                final int idx = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    return paymentService.resolveFromCallbackOrRecon(
                            "PAY-RACE-1", BillerResult.SUCCESS, "Concurrent confirmation #" + idx
                    );
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            for (Future<PaymentResponse> f : futures) {
                assertThat(f.get(10, TimeUnit.SECONDS).state()).isEqualTo(PaymentStatus.COMPLETED);
            }
        } finally {
            pool.shutdownNow();
        }

        verify(walletService, times(1)).captureHold(
                eq(WALLET_ID), eq(777L), eq(CUSTOMER_ID),
                eq(new BigDecimal("51.00")), eq(new BigDecimal("1.00")), anyString()
        );
        verify(domainEventPublisher, times(1)).publish(any(PaymentCompletedEvent.class));
    }

    @Test
    void pay_FastAsyncCallbackCompletesBeforeDispatchReturns_DoesNotOverwriteTerminalState() {
        Biller topUpNet = billerOf(TOPUPNET_ID, "TOPUPNET", "TopUpNet", ProcessingMode.ASYNC_CALLBACK);
        BillerService service = serviceOf(TOPUPNET_SERVICE_ID, topUpNet, "Mobile Recharge");
        BillInquiry inquiry = inquiryOf(
                65L, CUSTOMER_ID, TOPUPNET_ID, TOPUPNET_SERVICE_ID,
                new BigDecimal("50.00"), new BigDecimal("1.00"), NOW.plusSeconds(200)
        );
        stubPayPrerequisites(topUpNet, service, inquiry, VerificationLevel.BASIC, BigDecimal.ZERO);

        // Simulate webhook callback already updating Payment to COMPLETED in DB before billerGatewayService.pay returns
        when(billerGatewayService.pay(any(BillerPaymentRequest.class))).thenAnswer(inv -> {
            BillerPaymentRequest req = inv.getArgument(0);
            Payment alreadyCompleted = Payment.builder()
                    .id(1001L)
                    .reference(req.paymentReference())
                    .inquiryId(65L)
                    .customerId(CUSTOMER_ID)
                    .fundingWalletId(WALLET_ID)
                    .billerId(TOPUPNET_ID)
                    .serviceId(TOPUPNET_SERVICE_ID)
                    .inputValues(Map.of("mobileNumber", "01012345678"))
                    .billAmount(new BigDecimal("50.00"))
                    .serviceFee(new BigDecimal("1.00"))
                    .totalAmount(new BigDecimal("51.00"))
                    .state(PaymentStatus.COMPLETED)
                    .billerReference("TUN-FAST-CB")
                    .createdAt(NOW)
                    .completedAt(NOW)
                    .build();
            when(paymentRepository.findById(anyLong())).thenReturn(Optional.of(alreadyCompleted));
            return new BillerPaymentResponse(
                    "TOPUPNET", req.paymentReference(), "TUN-FAST-CB",
                    BillerResult.ACCEPTED, null, null, "{\"status\":\"accepted\"}", NOW
            );
        });

        PaymentResponse resp = paymentService.pay(CUSTOMER_ID, "idem-fast-cb", new CreatePaymentRequest(65L, null));

        assertThat(resp.state()).isEqualTo(PaymentStatus.COMPLETED);
        verify(walletService, never()).captureHold(any(), any(), any(), any(), any(), any());
        verify(walletService, never()).releaseHold(any(), any(), any(), any(), any());
    }

    private void stubPayPrerequisites(
            Biller biller,
            BillerService service,
            BillInquiry inquiry,
            VerificationLevel level,
            BigDecimal todayTotal
    ) {
        when(idempotencyRecordRepository.findByCustomerIdAndIdempotencyKey(eq(CUSTOMER_ID), anyString()))
                .thenReturn(Optional.empty());
        stubPayPrerequisitesWithoutIdempotency(biller, service, inquiry, level, todayTotal);
    }

    @SuppressWarnings("unchecked")
    private void stubPayPrerequisitesWithoutIdempotency(
            Biller biller,
            BillerService service,
            BillInquiry inquiry,
            VerificationLevel level,
            BigDecimal todayTotal
    ) {
        when(billInquiryRepository.findById(inquiry.getId())).thenReturn(Optional.of(inquiry));
        when(catalogService.getActiveBiller(biller.getId())).thenReturn(biller);
        when(catalogService.getActiveService(service.getId())).thenReturn(service);
        when(walletService.getCustomerProfile(CUSTOMER_ID)).thenReturn(profileOf(level));
        lenient().when(configurationService.getDecimal(ConfigurationService.SINGLE_PAYMENT_MIN))
                .thenReturn(new BigDecimal("5.00"));
        lenient().when(configurationService.getDecimal(ConfigurationService.SINGLE_PAYMENT_MAX))
                .thenReturn(new BigDecimal("10000.00"));
        lenient().when(configurationService.getDecimal(ConfigurationService.DAILY_LIMIT_BASIC))
                .thenReturn(new BigDecimal("5000.00"));
        lenient().when(configurationService.getDecimal(ConfigurationService.DAILY_LIMIT_VERIFIED))
                .thenReturn(new BigDecimal("30000.00"));
        lenient().when(paymentRepository.sumTotalAmountByCustomerIdAndStatesBetween(
                eq(CUSTOMER_ID), any(Collection.class), any(Instant.class), any(Instant.class)
        )).thenReturn(todayTotal);
    }

    private Biller billerOf(Long id, String code, String name, ProcessingMode mode) {
        return Biller.builder()
                .id(id)
                .code(code)
                .name(name)
                .category("UTILITY")
                .integrationType(mode)
                .status(BillerStatus.ACTIVE)
                .build();
    }

    private BillerService serviceOf(Long id, Biller biller, String name) {
        return BillerService.builder()
                .id(id)
                .biller(biller)
                .name(name)
                .minAmount(new BigDecimal("5.00"))
                .maxAmount(new BigDecimal("10000.00"))
                .status(BillerStatus.ACTIVE)
                .build();
    }

    private BillInquiry inquiryOf(
            Long id, Long customerId, Long billerId, Long serviceId,
            BigDecimal billAmount, BigDecimal fee, Instant expiresAt
    ) {
        return BillInquiry.builder()
                .id(id)
                .customerId(customerId)
                .billerId(billerId)
                .serviceId(serviceId)
                .inputValues(Map.of("meterNumber", "10000001"))
                .billAmount(billAmount)
                .serviceFee(fee)
                .totalAmount(billAmount.add(fee))
                .createdAt(NOW.minusSeconds(10))
                .expiresAt(expiresAt)
                .build();
    }

    private CustomerProfileDto profileOf(VerificationLevel level) {
        return new CustomerProfileDto(
                CUSTOMER_ID,
                WALLET_ID,
                "Omar Khaled",
                "01012345678",
                "omar@example.com",
                PreferredLanguage.EN,
                AccountStatus.ACTIVE,
                level,
                false,
                null
        );
    }
}
