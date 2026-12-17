package com.paylink.payment.service;

import com.paylink.biller.model.Biller;
import com.paylink.biller.model.BillerService;
import com.paylink.biller.model.BillerStatus;
import com.paylink.biller.model.ProcessingMode;
import com.paylink.biller.service.CatalogService;
import com.paylink.common.event.DomainEventPublisher;
import com.paylink.common.exception.InvalidRequestException;
import com.paylink.common.exception.ResourceNotFoundException;
import com.paylink.common.service.AuditService;
import com.paylink.common.service.ConfigurationService;
import com.paylink.fee.service.FeeService;
import com.paylink.integration.dto.BillerInquiryRequest;
import com.paylink.integration.dto.BillerInquiryResponse;
import com.paylink.integration.service.BillerGatewayService;
import com.paylink.payment.dto.BillInquiryResponse;
import com.paylink.payment.dto.CreateInquiryRequest;
import com.paylink.payment.dto.CreatePaymentRequest;
import com.paylink.payment.model.BillInquiry;
import com.paylink.payment.repository.BillInquiryRepository;
import com.paylink.payment.repository.IdempotencyRecordRepository;
import com.paylink.payment.repository.PaymentRepository;
import com.paylink.payment.repository.PaymentTransitionRepository;
import com.paylink.wallet.service.WalletService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BillInquiryServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");
    private static final Long CUSTOMER_ID = 42L;
    private static final Long OTHER_CUSTOMER_ID = 99L;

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
    private AtomicLong idSeq;

    @BeforeEach
    void setUp() {
        idSeq = new AtomicLong(100L);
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
                (PlatformTransactionManager) null
        );
        lenient().when(configurationService.getInt(ConfigurationService.INQUIRY_TTL_MINUTES)).thenReturn(5);
        lenient().when(billInquiryRepository.save(any(BillInquiry.class))).thenAnswer(inv -> {
            BillInquiry inquiry = inv.getArgument(0);
            if (inquiry.getId() == null) {
                inquiry.setId(idSeq.incrementAndGet());
            }
            return inquiry;
        });
    }

    @Test
    void createInquiry_ElectroCo_InvokesGatewayAndFeeServiceAndLocks5MinTtl() {
        Biller electroCo = activeBiller(1L, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService service = activeService(11L, electroCo, "Electricity Bill");
        Map<String, Object> inputs = Map.of("meterNumber", "10000001");

        when(catalogService.getActiveBiller(1L)).thenReturn(electroCo);
        when(catalogService.getActiveService(11L)).thenReturn(service);
        when(billerGatewayService.inquire(any(BillerInquiryRequest.class))).thenReturn(
                new BillerInquiryResponse(
                        "ELECTROCO", "10000001", "Ahmed Hassan",
                        new BigDecimal("350.00"), "EGP", "2026-12", "UNPAID", "{}"
                )
        );
        when(feeService.calculateFee(1L, 11L, new BigDecimal("350.00"))).thenReturn(new BigDecimal("2.50"));

        BillInquiryResponse resp = paymentService.createInquiry(
                CUSTOMER_ID, new CreateInquiryRequest(1L, 11L, inputs, null)
        );

        assertThat(resp.inquiryId()).isNotNull();
        assertThat(resp.billerCode()).isEqualTo("ELECTROCO");
        assertThat(resp.billAmount()).isEqualByComparingTo("350.00");
        assertThat(resp.serviceFee()).isEqualByComparingTo("2.50");
        assertThat(resp.totalAmount()).isEqualByComparingTo("352.50");
        assertThat(resp.expiresAt()).isEqualTo(NOW.plusSeconds(300));
        verify(catalogService).validateInputValues(service, inputs);
        verify(billerGatewayService).inquire(new BillerInquiryRequest("ELECTROCO", inputs));
        verify(feeService).calculateFee(1L, 11L, new BigDecimal("350.00"));
    }

    @Test
    void createInquiry_AquaCo_InvokesGatewayAndComputesExactBigDecimalTotals() {
        Biller aquaCo = activeBiller(2L, "AQUACO", "AquaCo", ProcessingMode.SYNC);
        BillerService service = activeService(12L, aquaCo, "Water Bill");
        Map<String, Object> inputs = Map.of("subscriberRef", "WTR-100001");

        when(catalogService.getActiveBiller(2L)).thenReturn(aquaCo);
        when(catalogService.getActiveService(12L)).thenReturn(service);
        when(billerGatewayService.inquire(any(BillerInquiryRequest.class))).thenReturn(
                new BillerInquiryResponse(
                        "AQUACO", "WTR-100001", "Mona Ali",
                        new BigDecimal("199.95"), "EGP", "2026-12", "UNPAID", "<xml/>"
                )
        );
        when(feeService.calculateFee(2L, 12L, new BigDecimal("199.95"))).thenReturn(new BigDecimal("2.00"));

        BillInquiryResponse resp = paymentService.createInquiry(
                CUSTOMER_ID, new CreateInquiryRequest(2L, 12L, inputs, null)
        );

        assertThat(resp.billAmount()).isEqualByComparingTo("199.95");
        assertThat(resp.serviceFee()).isEqualByComparingTo("2.00");
        assertThat(resp.totalAmount()).isEqualByComparingTo("201.95");
        assertThat(resp.expiresAt()).isEqualTo(NOW.plusSeconds(300));
    }

    @Test
    void createInquiry_TopUpNet_AcceptsUserAmountAndComputesPercentageFeeWithExactBigDecimal() {
        Biller topUpNet = activeBiller(3L, "TOPUPNET", "TopUpNet", ProcessingMode.ASYNC_CALLBACK);
        BillerService service = activeService(13L, topUpNet, "Mobile Recharge");
        Map<String, Object> inputs = Map.of("mobileNumber", "01012345678");

        when(catalogService.getActiveBiller(3L)).thenReturn(topUpNet);
        when(catalogService.getActiveService(13L)).thenReturn(service);
        when(billerGatewayService.inquire(any(BillerInquiryRequest.class))).thenReturn(
                new BillerInquiryResponse("TOPUPNET", "01012345678", null, null, "EGP", null, "AVAILABLE", null)
        );
        // 1.5% of 133.33 = 1.99995 -> HALF_UP = 2.00
        when(feeService.calculateFee(3L, 13L, new BigDecimal("133.33"))).thenReturn(new BigDecimal("2.00"));

        BillInquiryResponse resp = paymentService.createInquiry(
                CUSTOMER_ID, new CreateInquiryRequest(3L, 13L, inputs, new BigDecimal("133.33"))
        );

        assertThat(resp.billAmount()).isEqualByComparingTo("133.33");
        assertThat(resp.serviceFee()).isEqualByComparingTo("2.00");
        assertThat(resp.totalAmount()).isEqualByComparingTo("135.33");
        assertThat(resp.expiresAt()).isEqualTo(NOW.plusSeconds(300));

        ArgumentCaptor<BillInquiry> captor = ArgumentCaptor.forClass(BillInquiry.class);
        verify(billInquiryRepository).save(captor.capture());
        assertThat(captor.getValue().getBillAmount().scale()).isEqualTo(2);
        assertThat(captor.getValue().getServiceFee().scale()).isEqualTo(2);
        assertThat(captor.getValue().getTotalAmount().scale()).isEqualTo(2);
    }

    @Test
    void createInquiry_DisabledBiller_ThrowsResourceNotFoundWithoutCallingGateway() {
        when(catalogService.getActiveBiller(99L))
                .thenThrow(new ResourceNotFoundException("Active biller not found: 99"));

        assertThatThrownBy(() -> paymentService.createInquiry(
                CUSTOMER_ID, new CreateInquiryRequest(99L, 11L, Map.of("meterNumber", "10000001"), null)
        )).isInstanceOf(ResourceNotFoundException.class);
        verify(billerGatewayService, never()).inquire(any());
        verify(billInquiryRepository, never()).save(any());
    }

    @Test
    void createInquiry_DisabledService_ThrowsResourceNotFoundWithoutCallingGateway() {
        Biller electroCo = activeBiller(1L, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        when(catalogService.getActiveBiller(1L)).thenReturn(electroCo);
        when(catalogService.getActiveService(88L))
                .thenThrow(new ResourceNotFoundException("Active service not found: 88"));

        assertThatThrownBy(() -> paymentService.createInquiry(
                CUSTOMER_ID, new CreateInquiryRequest(1L, 88L, Map.of("meterNumber", "10000001"), null)
        )).isInstanceOf(ResourceNotFoundException.class);
        verify(billerGatewayService, never()).inquire(any());
    }

    @Test
    void createInquiry_InvalidInputFields_ThrowsInvalidRequestWithoutCallingGateway() {
        Biller electroCo = activeBiller(1L, "ELECTROCO", "ElectroCo", ProcessingMode.SYNC);
        BillerService service = activeService(11L, electroCo, "Electricity Bill");
        Map<String, Object> badInputs = Map.of("meterNumber", "BAD");

        when(catalogService.getActiveBiller(1L)).thenReturn(electroCo);
        when(catalogService.getActiveService(11L)).thenReturn(service);
        doThrow(new InvalidRequestException("meterNumber must be 8 digits"))
                .when(catalogService).validateInputValues(service, badInputs);

        assertThatThrownBy(() -> paymentService.createInquiry(
                CUSTOMER_ID, new CreateInquiryRequest(1L, 11L, badInputs, null)
        )).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("meterNumber");
        verify(billerGatewayService, never()).inquire(any());
    }

    @Test
    void getInquiry_AnotherCustomer_ThrowsAccessDenied() {
        BillInquiry inquiry = BillInquiry.builder()
                .id(501L)
                .customerId(OTHER_CUSTOMER_ID)
                .billerId(1L)
                .serviceId(11L)
                .inputValues(Map.of("meterNumber", "10000001"))
                .billAmount(new BigDecimal("100.00"))
                .serviceFee(new BigDecimal("2.50"))
                .totalAmount(new BigDecimal("102.50"))
                .createdAt(NOW)
                .expiresAt(NOW.plusSeconds(300))
                .build();
        when(billInquiryRepository.findById(501L)).thenReturn(Optional.of(inquiry));

        assertThatThrownBy(() -> paymentService.getInquiry(CUSTOMER_ID, 501L))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void pay_ExpiredInquiry_RejectedBeforeTouchingWalletOrBiller() {
        BillInquiry expired = BillInquiry.builder()
                .id(502L)
                .customerId(CUSTOMER_ID)
                .billerId(1L)
                .serviceId(11L)
                .inputValues(Map.of("meterNumber", "10000001"))
                .billAmount(new BigDecimal("100.00"))
                .serviceFee(new BigDecimal("2.50"))
                .totalAmount(new BigDecimal("102.50"))
                .createdAt(NOW.minusSeconds(301))
                .expiresAt(NOW.minusSeconds(1))
                .build();
        when(idempotencyRecordRepository.findByCustomerIdAndIdempotencyKey(CUSTOMER_ID, "key-exp"))
                .thenReturn(Optional.empty());
        when(billInquiryRepository.findById(502L)).thenReturn(Optional.of(expired));

        assertThatThrownBy(() -> paymentService.pay(CUSTOMER_ID, "key-exp", new CreatePaymentRequest(502L, null)))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("expired");
        verify(walletService, never()).holdFunds(any(), any(), any(), any(), any());
        verify(billerGatewayService, never()).pay(any());
    }

    private Biller activeBiller(Long id, String code, String name, ProcessingMode mode) {
        return Biller.builder()
                .id(id)
                .code(code)
                .name(name)
                .category("UTILITY")
                .integrationType(mode)
                .status(BillerStatus.ACTIVE)
                .build();
    }

    private BillerService activeService(Long id, Biller biller, String name) {
        return BillerService.builder()
                .id(id)
                .biller(biller)
                .name(name)
                .minAmount(new BigDecimal("5.00"))
                .maxAmount(new BigDecimal("10000.00"))
                .status(BillerStatus.ACTIVE)
                .build();
    }
}
