package com.paylink.payment.service;

import com.paylink.biller.model.Biller;
import com.paylink.biller.model.BillerService;
import com.paylink.biller.model.BillerStatus;
import com.paylink.biller.model.ProcessingMode;
import com.paylink.biller.service.CatalogService;
import com.paylink.common.event.DomainEventPublisher;
import com.paylink.common.exception.PaymentLimitExceededException;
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
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentLimitValidationTest {

    private static final Instant DEFAULT_NOW = Instant.parse("2026-12-16T12:00:00Z");
    private static final Long CUSTOMER_ID = 42L;
    private static final Long WALLET_ID = 10L;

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

    private AtomicLong idSeq;
    private Biller electroCo;
    private BillerService electroService;

    @BeforeEach
    void setUp() {
        idSeq = new AtomicLong(1000L);
        electroCo = Biller.builder()
                .id(1L).code("ELECTROCO").name("ElectroCo")
                .category("UTILITY").integrationType(ProcessingMode.SYNC).status(BillerStatus.ACTIVE)
                .build();
        electroService = BillerService.builder()
                .id(11L).biller(electroCo).name("Electricity Bill")
                .minAmount(new BigDecimal("1.00")).maxAmount(new BigDecimal("50000.00")).status(BillerStatus.ACTIVE)
                .build();

        lenient().when(configurationService.getDecimal(ConfigurationService.SINGLE_PAYMENT_MIN))
                .thenReturn(new BigDecimal("5.00"));
        lenient().when(configurationService.getDecimal(ConfigurationService.SINGLE_PAYMENT_MAX))
                .thenReturn(new BigDecimal("10000.00"));
        lenient().when(configurationService.getDecimal(ConfigurationService.DAILY_LIMIT_BASIC))
                .thenReturn(new BigDecimal("5000.00"));
        lenient().when(configurationService.getDecimal(ConfigurationService.DAILY_LIMIT_VERIFIED))
                .thenReturn(new BigDecimal("30000.00"));

        lenient().when(catalogService.getActiveBiller(1L)).thenReturn(electroCo);
        lenient().when(catalogService.getActiveService(11L)).thenReturn(electroService);
        lenient().when(idempotencyRecordRepository.findByCustomerIdAndIdempotencyKey(eq(CUSTOMER_ID), anyString()))
                .thenReturn(Optional.empty());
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
        lenient().when(billerGatewayService.pay(any(BillerPaymentRequest.class))).thenAnswer(inv -> {
            BillerPaymentRequest req = inv.getArgument(0);
            return new BillerPaymentResponse(
                    "ELECTROCO", req.paymentReference(), "EC-OK",
                    BillerResult.SUCCESS, null, null, "{\"status\":\"paid\"}", DEFAULT_NOW
            );
        });
    }

    @Test
    void singlePaymentBoundary_4_99_RejectedWithZeroFundsHeld() {
        PaymentService service = serviceAt(DEFAULT_NOW);
        List<PaymentTransition> recorded = captureTransitions();
        stubInquiryAndSpend(1L, new BigDecimal("4.99"), VerificationLevel.VERIFIED, BigDecimal.ZERO, DEFAULT_NOW);

        assertThatThrownBy(() -> service.pay(CUSTOMER_ID, "k-499", new CreatePaymentRequest(1L, null)))
                .isInstanceOf(PaymentLimitExceededException.class);

        verify(walletService, never()).holdFunds(any(), any(), any(), any(), any());
        verify(billerGatewayService, never()).pay(any());
        assertThat(recorded).extracting(PaymentTransition::getFromState, PaymentTransition::getToState)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(PaymentStatus.INITIATED, PaymentStatus.REJECTED));
    }

    @Test
    void singlePaymentBoundary_5_00_Allowed() {
        PaymentService service = serviceAt(DEFAULT_NOW);
        stubInquiryAndSpend(2L, new BigDecimal("5.00"), VerificationLevel.BASIC, BigDecimal.ZERO, DEFAULT_NOW);

        PaymentResponse resp = service.pay(CUSTOMER_ID, "k-500", new CreatePaymentRequest(2L, null));

        assertThat(resp.state()).isEqualTo(PaymentStatus.COMPLETED);
    }

    @Test
    void singlePaymentBoundary_10000_00_AllowedForVerified() {
        PaymentService service = serviceAt(DEFAULT_NOW);
        stubInquiryAndSpend(3L, new BigDecimal("10000.00"), VerificationLevel.VERIFIED, BigDecimal.ZERO, DEFAULT_NOW);

        PaymentResponse resp = service.pay(CUSTOMER_ID, "k-10000", new CreatePaymentRequest(3L, null));

        assertThat(resp.state()).isEqualTo(PaymentStatus.COMPLETED);
    }

    @Test
    void singlePaymentBoundary_10000_01_RejectedWithZeroFundsHeld() {
        PaymentService service = serviceAt(DEFAULT_NOW);
        List<PaymentTransition> recorded = captureTransitions();
        stubInquiryAndSpend(4L, new BigDecimal("10000.01"), VerificationLevel.VERIFIED, BigDecimal.ZERO, DEFAULT_NOW);

        assertThatThrownBy(() -> service.pay(CUSTOMER_ID, "k-1000001", new CreatePaymentRequest(4L, null)))
                .isInstanceOf(PaymentLimitExceededException.class);

        verify(walletService, never()).holdFunds(any(), any(), any(), any(), any());
        verify(billerGatewayService, never()).pay(any());
        assertThat(recorded).extracting(PaymentTransition::getToState).containsExactly(PaymentStatus.REJECTED);
    }

    @Test
    void dailyLimitBasic_Exact5000_00_Allowed() {
        PaymentService service = serviceAt(DEFAULT_NOW);
        stubInquiryAndSpend(5L, new BigDecimal("1000.00"), VerificationLevel.BASIC,
                new BigDecimal("4000.00"), DEFAULT_NOW);

        PaymentResponse resp = service.pay(CUSTOMER_ID, "k-basic-ok", new CreatePaymentRequest(5L, null));

        assertThat(resp.state()).isEqualTo(PaymentStatus.COMPLETED);
    }

    @Test
    void dailyLimitBasic_5000_01_RejectedWithZeroFundsHeld() {
        PaymentService service = serviceAt(DEFAULT_NOW);
        List<PaymentTransition> recorded = captureTransitions();
        stubInquiryAndSpend(6L, new BigDecimal("1000.01"), VerificationLevel.BASIC,
                new BigDecimal("4000.00"), DEFAULT_NOW);

        assertThatThrownBy(() -> service.pay(CUSTOMER_ID, "k-basic-fail", new CreatePaymentRequest(6L, null)))
                .isInstanceOf(PaymentLimitExceededException.class)
                .hasMessageContaining("5000.00");

        verify(walletService, never()).holdFunds(any(), any(), any(), any(), any());
        verify(billerGatewayService, never()).pay(any());
        assertThat(recorded).extracting(PaymentTransition::getToState).containsExactly(PaymentStatus.REJECTED);
    }

    @Test
    void dailyLimitVerified_Exact30000_00_Allowed() {
        PaymentService service = serviceAt(DEFAULT_NOW);
        stubInquiryAndSpend(7L, new BigDecimal("5000.00"), VerificationLevel.VERIFIED,
                new BigDecimal("25000.00"), DEFAULT_NOW);

        PaymentResponse resp = service.pay(CUSTOMER_ID, "k-ver-ok", new CreatePaymentRequest(7L, null));

        assertThat(resp.state()).isEqualTo(PaymentStatus.COMPLETED);
    }

    @Test
    void dailyLimitVerified_30000_01_RejectedWithZeroFundsHeld() {
        PaymentService service = serviceAt(DEFAULT_NOW);
        List<PaymentTransition> recorded = captureTransitions();
        stubInquiryAndSpend(8L, new BigDecimal("5000.01"), VerificationLevel.VERIFIED,
                new BigDecimal("25000.00"), DEFAULT_NOW);

        assertThatThrownBy(() -> service.pay(CUSTOMER_ID, "k-ver-fail", new CreatePaymentRequest(8L, null)))
                .isInstanceOf(PaymentLimitExceededException.class)
                .hasMessageContaining("30000.00");

        verify(walletService, never()).holdFunds(any(), any(), any(), any(), any());
        verify(billerGatewayService, never()).pay(any());
        assertThat(recorded).extracting(PaymentTransition::getToState).containsExactly(PaymentStatus.REJECTED);
    }

    @Test
    @SuppressWarnings("unchecked")
    void dailyLimitQuery_IncludesOnlyCountedStatesAndExcludesRejectedFailedRefundedInitiated() {
        PaymentService service = serviceAt(DEFAULT_NOW);
        stubInquiryAndSpend(9L, new BigDecimal("100.00"), VerificationLevel.BASIC, BigDecimal.ZERO, DEFAULT_NOW);

        service.pay(CUSTOMER_ID, "k-states", new CreatePaymentRequest(9L, null));

        ArgumentCaptor<Collection<PaymentStatus>> statesCaptor = ArgumentCaptor.forClass(Collection.class);
        verify(paymentRepository).sumTotalAmountByCustomerIdAndStatesBetween(
                eq(CUSTOMER_ID), statesCaptor.capture(), any(Instant.class), any(Instant.class)
        );
        assertThat(statesCaptor.getValue())
                .containsExactlyInAnyOrder(
                        PaymentStatus.FUNDS_HELD,
                        PaymentStatus.SENT_TO_BILLER,
                        PaymentStatus.UNKNOWN,
                        PaymentStatus.COMPLETED
                )
                .doesNotContain(
                        PaymentStatus.INITIATED,
                        PaymentStatus.REJECTED,
                        PaymentStatus.FAILED,
                        PaymentStatus.REFUNDED
                );
    }

    @Test
    @SuppressWarnings("unchecked")
    void cairoMidnightBoundary_PaymentBeforeCairoMidnightDoesNotCountTowardNewCairoDay() {
        // 2026-12-16 23:59:59 Africa/Cairo (UTC+2) == 2026-12-16T21:59:59Z
        Instant beforeCairoMidnight = Instant.parse("2026-12-16T21:59:59Z");
        // 2026-12-17 00:00:01 Africa/Cairo (UTC+2) == 2026-12-16T22:00:01Z (STILL Dec 16 in UTC!)
        Instant afterCairoMidnight = Instant.parse("2026-12-16T22:00:01Z");

        Instant dec16Start = Instant.parse("2026-12-15T22:00:00Z");
        Instant dec17Start = Instant.parse("2026-12-16T22:00:00Z");
        Instant dec18Start = Instant.parse("2026-12-17T22:00:00Z");

        // Dec 16 Cairo has 4900.00 spent; Dec 17 Cairo starts fresh at 0.00
        when(paymentRepository.sumTotalAmountByCustomerIdAndStatesBetween(
                eq(CUSTOMER_ID), any(Collection.class), eq(dec16Start), eq(dec17Start)
        )).thenReturn(new BigDecimal("4900.00"));
        when(paymentRepository.sumTotalAmountByCustomerIdAndStatesBetween(
                eq(CUSTOMER_ID), any(Collection.class), eq(dec17Start), eq(dec18Start)
        )).thenReturn(BigDecimal.ZERO);

        when(walletService.getCustomerProfile(CUSTOMER_ID)).thenReturn(profile(VerificationLevel.BASIC));

        // 1 second before Cairo midnight: 4900 + 200 = 5100 > 5000 -> REJECTED
        BillInquiry inqBefore = inquiry(10L, new BigDecimal("200.00"), beforeCairoMidnight);
        when(billInquiryRepository.findById(10L)).thenReturn(Optional.of(inqBefore));
        PaymentService beforeService = serviceAt(beforeCairoMidnight);
        assertThatThrownBy(() -> beforeService.pay(CUSTOMER_ID, "k-before-mid", new CreatePaymentRequest(10L, null)))
                .isInstanceOf(PaymentLimitExceededException.class);
        verify(walletService, never()).holdFunds(any(), any(), any(), any(), any());

        // 1 second after Cairo midnight (still Dec 16 UTC!): new Cairo day -> 0 + 200 <= 5000 -> ALLOWED!
        BillInquiry inqAfter = inquiry(11L, new BigDecimal("200.00"), afterCairoMidnight);
        when(billInquiryRepository.findById(11L)).thenReturn(Optional.of(inqAfter));
        PaymentService afterService = serviceAt(afterCairoMidnight);
        PaymentResponse resp = afterService.pay(CUSTOMER_ID, "k-after-mid", new CreatePaymentRequest(11L, null));
        assertThat(resp.state()).isEqualTo(PaymentStatus.COMPLETED);
    }

    private PaymentService serviceAt(Instant fixedInstant) {
        PaymentTransitionService transitionService = new PaymentTransitionService(
                paymentRepository, paymentTransitionRepository, auditService
        );
        return new PaymentService(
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
                Clock.fixed(fixedInstant, ZoneOffset.UTC),
                (PlatformTransactionManager) null
        );
    }

    @SuppressWarnings("unchecked")
    private void stubInquiryAndSpend(
            Long inquiryId, BigDecimal totalAmount, VerificationLevel tier, BigDecimal todayUsed, Instant now
    ) {
        when(billInquiryRepository.findById(inquiryId)).thenReturn(Optional.of(inquiry(inquiryId, totalAmount, now)));
        when(walletService.getCustomerProfile(CUSTOMER_ID)).thenReturn(profile(tier));
        lenient().when(paymentRepository.sumTotalAmountByCustomerIdAndStatesBetween(
                eq(CUSTOMER_ID), any(Collection.class), any(Instant.class), any(Instant.class)
        )).thenReturn(todayUsed);
    }

    private BillInquiry inquiry(Long id, BigDecimal totalAmount, Instant now) {
        BigDecimal fee = new BigDecimal("1.00");
        BigDecimal bill = totalAmount.subtract(fee);
        return BillInquiry.builder()
                .id(id)
                .customerId(CUSTOMER_ID)
                .billerId(1L)
                .serviceId(11L)
                .inputValues(Map.of("meterNumber", "10000001"))
                .billAmount(bill)
                .serviceFee(fee)
                .totalAmount(totalAmount)
                .createdAt(now.minusSeconds(10))
                .expiresAt(now.plusSeconds(290))
                .build();
    }

    private CustomerProfileDto profile(VerificationLevel level) {
        return new CustomerProfileDto(
                CUSTOMER_ID, WALLET_ID, "Test User", "01012345678", "test@example.com",
                PreferredLanguage.EN, AccountStatus.ACTIVE, level, false, null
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
