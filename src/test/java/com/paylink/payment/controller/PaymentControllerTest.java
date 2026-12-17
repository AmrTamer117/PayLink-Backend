package com.paylink.payment.controller;

import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.common.exception.BusinessConflictException;
import com.paylink.common.exception.GlobalExceptionHandler;
import com.paylink.common.exception.InvalidRequestException;
import com.paylink.common.exception.PaymentLimitExceededException;
import com.paylink.common.exception.ResourceNotFoundException;
import com.paylink.payment.dto.BillInquiryResponse;
import com.paylink.payment.dto.CreateInquiryRequest;
import com.paylink.payment.dto.CreatePaymentRequest;
import com.paylink.payment.dto.PagedPaymentResponse;
import com.paylink.payment.dto.PaymentResponse;
import com.paylink.payment.dto.PaymentTransitionResponse;
import com.paylink.payment.dto.SupportPaymentDetailResponse;
import com.paylink.payment.model.PaymentStatus;
import com.paylink.payment.service.PaymentService;
import com.paylink.wallet.dto.LedgerEntryResponse;
import com.paylink.wallet.model.BalanceBucket;
import com.paylink.wallet.model.Customer;
import com.paylink.wallet.model.Role;
import com.paylink.wallet.model.SupportAccount;
import com.paylink.wallet.model.TransactionType;
import io.swagger.v3.oas.annotations.Operation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class PaymentControllerTest {

    private static final Long CUSTOMER_ID = 42L;
    private static final Long SUPPORT_ID = 99L;
    private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");

    @Mock
    private PaymentService paymentService;

    private MockMvc mockMvc;
    private CustomUserDetails currentPrincipal;

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();

        currentPrincipal = customerPrincipal(CUSTOMER_ID);

        HandlerMethodArgumentResolver principalResolver = new HandlerMethodArgumentResolver() {
            @Override
            public boolean supportsParameter(MethodParameter parameter) {
                return parameter.hasParameterAnnotation(AuthenticationPrincipal.class)
                        && CustomUserDetails.class.isAssignableFrom(parameter.getParameterType());
            }

            @Override
            public Object resolveArgument(
                    MethodParameter parameter,
                    ModelAndViewContainer mavContainer,
                    NativeWebRequest webRequest,
                    WebDataBinderFactory binderFactory
            ) {
                return currentPrincipal;
            }
        };

        PaymentController controller = new PaymentController(paymentService);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setCustomArgumentResolvers(principalResolver)
                .setValidator(validator)
                .build();
    }

    @Test
    void endpoints_HaveExpectedPreAuthorizeAndOpenApiAnnotations() throws NoSuchMethodException {
        assertRoleAndOpenApi(
                PaymentController.class.getMethod(
                        "createInquiry", CustomUserDetails.class, CreateInquiryRequest.class
                ),
                "hasRole('CUSTOMER')"
        );
        assertRoleAndOpenApi(
                PaymentController.class.getMethod("getInquiry", Long.class, CustomUserDetails.class),
                "hasRole('CUSTOMER')"
        );
        assertRoleAndOpenApi(
                PaymentController.class.getMethod(
                        "createPayment", CustomUserDetails.class, String.class, CreatePaymentRequest.class
                ),
                "hasRole('CUSTOMER')"
        );
        assertRoleAndOpenApi(
                PaymentController.class.getMethod(
                        "getMyPayments", CustomUserDetails.class, int.class, int.class
                ),
                "hasRole('CUSTOMER')"
        );
        assertRoleAndOpenApi(
                PaymentController.class.getMethod("getSupportPaymentDetails", String.class),
                "hasAnyRole('SUPPORT', 'ADMIN')"
        );
    }

    @Test
    void createInquiry_ValidPayload_Returns201WithFeeBreakdownAndExpiresAt() throws Exception {
        BillInquiryResponse resp = new BillInquiryResponse(
                50L, 1L, "ELECTROCO", "ElectroCo", 11L, "Electricity Bill Payment",
                Map.of("meterNumber", "10000001"), "Ahmed Hassan",
                new BigDecimal("350.00"), new BigDecimal("2.50"), new BigDecimal("352.50"),
                "EGP", NOW, NOW.plusSeconds(300)
        );
        when(paymentService.createInquiry(eq(CUSTOMER_ID), any(CreateInquiryRequest.class))).thenReturn(resp);

        String body = """
                {
                  "billerId": 1,
                  "serviceId": 11,
                  "inputValues": {"meterNumber": "10000001"}
                }
                """;

        mockMvc.perform(post("/api/v1/inquiries")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.inquiryId").value(50))
                .andExpect(jsonPath("$.billAmount").value(350.00))
                .andExpect(jsonPath("$.serviceFee").value(2.50))
                .andExpect(jsonPath("$.totalAmount").value(352.50));
    }

    @Test
    void getInquiry_Existing_Returns200() throws Exception {
        BillInquiryResponse resp = new BillInquiryResponse(
                50L, 1L, "ELECTROCO", "ElectroCo", 11L, "Electricity Bill Payment",
                Map.of("meterNumber", "10000001"), "Ahmed Hassan",
                new BigDecimal("350.00"), new BigDecimal("2.50"), new BigDecimal("352.50"),
                "EGP", NOW, NOW.plusSeconds(300)
        );
        when(paymentService.getInquiry(CUSTOMER_ID, 50L)).thenReturn(resp);

        mockMvc.perform(get("/api/v1/inquiries/50"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inquiryId").value(50))
                .andExpect(jsonPath("$.totalAmount").value(352.50));
    }

    @Test
    void createPayment_ValidWithIdempotencyKey_Returns201Completed() throws Exception {
        PaymentResponse resp = samplePaymentResponse("PAY-2026-0001", PaymentStatus.COMPLETED);
        when(paymentService.pay(eq(CUSTOMER_ID), eq("idem-key-1"), any(CreatePaymentRequest.class)))
                .thenReturn(resp);

        mockMvc.perform(post("/api/v1/payments")
                        .header("Idempotency-Key", "idem-key-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inquiryId\": 50}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reference").value("PAY-2026-0001"))
                .andExpect(jsonPath("$.state").value("COMPLETED"));
    }

    @Test
    void createPayment_MissingIdempotencyKey_Returns400() throws Exception {
        when(paymentService.pay(eq(CUSTOMER_ID), isNull(), any(CreatePaymentRequest.class)))
                .thenThrow(new InvalidRequestException("Idempotency-Key header is required"));

        mockMvc.perform(post("/api/v1/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inquiryId\": 50}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_REQUEST"));
    }

    @Test
    void createPayment_IdempotencyPayloadConflict_Returns409() throws Exception {
        when(paymentService.pay(eq(CUSTOMER_ID), eq("idem-dup"), any(CreatePaymentRequest.class)))
                .thenThrow(new BusinessConflictException("IDEMPOTENCY_KEY_CONFLICT", "Payload mismatch"));

        mockMvc.perform(post("/api/v1/payments")
                        .header("Idempotency-Key", "idem-dup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inquiryId\": 99}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_CONFLICT"));
    }

    @Test
    void createPayment_Fr18LimitExceeded_Returns422() throws Exception {
        when(paymentService.pay(eq(CUSTOMER_ID), eq("idem-limit"), any(CreatePaymentRequest.class)))
                .thenThrow(new PaymentLimitExceededException("Daily limit exceeded"));

        mockMvc.perform(post("/api/v1/payments")
                        .header("Idempotency-Key", "idem-limit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inquiryId\": 71}"))
                .andExpect(status().is(422))
                .andExpect(jsonPath("$.errorCode").value("PAYMENT_LIMIT_EXCEEDED"));
    }

    @Test
    void getMyPayments_Returns200Paginated() throws Exception {
        PagedPaymentResponse page = new PagedPaymentResponse(
                List.of(samplePaymentResponse("PAY-2026-0001", PaymentStatus.COMPLETED)),
                0, 20, 1L, 1, false, false
        );
        when(paymentService.getCustomerPayments(CUSTOMER_ID, 0, 20)).thenReturn(page);

        mockMvc.perform(get("/api/v1/payments/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].reference").value("PAY-2026-0001"))
                .andExpect(jsonPath("$.totalElements").value(1));
    }

    @Test
    void getSupportPaymentDetails_Existing_Returns200WithTimelineAndLedger() throws Exception {
        currentPrincipal = supportPrincipal(SUPPORT_ID);
        SupportPaymentDetailResponse detail = new SupportPaymentDetailResponse(
                samplePaymentResponse("PAY-SUP-1", PaymentStatus.COMPLETED),
                List.of(new PaymentTransitionResponse(
                        1L, PaymentStatus.SENT_TO_BILLER, PaymentStatus.COMPLETED,
                        "PAYMENT_STATE_TRANSITION", "Confirmed", "{}", NOW
                )),
                List.of(new LedgerEntryResponse(
                        100L, 10L, 1L, TransactionType.HOLD, BalanceBucket.AVAILABLE,
                        null, new BigDecimal("-352.50"), "Hold", NOW
                ))
        );
        when(paymentService.getSupportPaymentDetails("PAY-SUP-1")).thenReturn(detail);

        mockMvc.perform(get("/api/v1/support/payments/PAY-SUP-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payment.reference").value("PAY-SUP-1"))
                .andExpect(jsonPath("$.transitions[0].toState").value("COMPLETED"))
                .andExpect(jsonPath("$.ledgerEntries[0].entryId").value(100));
    }

    @Test
    void getSupportPaymentDetails_UnknownReference_Returns404() throws Exception {
        currentPrincipal = supportPrincipal(SUPPORT_ID);
        when(paymentService.getSupportPaymentDetails("PAY-MISSING"))
                .thenThrow(new ResourceNotFoundException("Payment not found: PAY-MISSING"));

        mockMvc.perform(get("/api/v1/support/payments/PAY-MISSING"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("RESOURCE_NOT_FOUND"));
    }

    private void assertRoleAndOpenApi(Method method, String expectedRole) {
        PreAuthorize auth = method.getAnnotation(PreAuthorize.class);
        assertThat(auth)
                .as("Method %s must have @PreAuthorize", method.getName())
                .isNotNull();
        assertThat(auth.value()).isEqualTo(expectedRole);

        Operation op = method.getAnnotation(Operation.class);
        assertThat(op)
                .as("Method %s must have @Operation", method.getName())
                .isNotNull();
        assertThat(op.summary()).isNotBlank();
    }

    private PaymentResponse samplePaymentResponse(String ref, PaymentStatus status) {
        return new PaymentResponse(
                1L, ref, 50L, CUSTOMER_ID, 1L, 11L, Map.of("meterNumber", "10000001"),
                new BigDecimal("350.00"), new BigDecimal("2.50"), new BigDecimal("352.50"),
                "EGP", status, null, "ELC-000001", null, NOW, NOW
        );
    }

    private CustomUserDetails customerPrincipal(Long id) {
        return new CustomUserDetails(Customer.builder()
                .id(id)
                .role(Role.CUSTOMER)
                .fullName("Omar Khaled")
                .phoneNumber("01012345678")
                .email("omar@example.com")
                .passwordHash("hashed")
                .build());
    }

    private CustomUserDetails supportPrincipal(Long id) {
        return new CustomUserDetails(SupportAccount.builder()
                .id(id)
                .role(Role.SUPPORT)
                .fullName("Support Specialist")
                .phoneNumber("01112345678")
                .email("support@paylink.eg")
                .passwordHash("hashed")
                .build());
    }
}
