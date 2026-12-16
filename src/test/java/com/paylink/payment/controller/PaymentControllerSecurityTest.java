package com.paylink.payment.controller;

import com.paylink.authentication.config.SecurityConfig;
import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.authentication.security.CustomUserDetailsService;
import com.paylink.authentication.security.JwtAuthenticationFilter;
import com.paylink.authentication.security.JwtTokenProvider;
import com.paylink.common.exception.BusinessConflictException;
import com.paylink.common.exception.GlobalExceptionHandler;
import com.paylink.common.exception.InvalidRequestException;
import com.paylink.common.exception.ResourceNotFoundException;
import com.paylink.payment.dto.BillInquiryResponse;
import com.paylink.payment.dto.PagedPaymentResponse;
import com.paylink.payment.dto.PaymentResponse;
import com.paylink.payment.dto.PaymentTransitionResponse;
import com.paylink.payment.dto.SupportPaymentDetailResponse;
import com.paylink.payment.model.PaymentStatus;
import com.paylink.payment.service.PaymentService;
import com.paylink.wallet.dto.LedgerEntryResponse;
import com.paylink.wallet.model.AdminAccount;
import com.paylink.wallet.model.Agent;
import com.paylink.wallet.model.BalanceBucket;
import com.paylink.wallet.model.Customer;
import com.paylink.wallet.model.Role;
import com.paylink.wallet.model.SupportAccount;
import com.paylink.wallet.model.TransactionType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = PaymentController.class)
@Import({
        SecurityConfig.class,
        JwtAuthenticationFilter.class,
        GlobalExceptionHandler.class,
        PaymentControllerSecurityTest.DisableDuplicateJwtFilterRegistration.class
})
class PaymentControllerSecurityTest {

    @TestConfiguration
    static class DisableDuplicateJwtFilterRegistration {
        @Bean
        FilterRegistrationBean<JwtAuthenticationFilter> jwtFilterRegistration(JwtAuthenticationFilter filter) {
            FilterRegistrationBean<JwtAuthenticationFilter> registration = new FilterRegistrationBean<>(filter);
            registration.setEnabled(false);
            return registration;
        }
    }

    private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PaymentService paymentService;

    @MockitoBean
    private JwtTokenProvider jwtTokenProvider;

    @MockitoBean
    private CustomUserDetailsService customUserDetailsService;

    @Test
    void unauthenticatedRequests_AllFiveEndpointsReturn401Unauthorized() throws Exception {
        mockMvc.perform(post("/api/v1/inquiries")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"billerId\":1,\"serviceId\":11,\"inputValues\":{}}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));

        mockMvc.perform(get("/api/v1/inquiries/10"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));

        mockMvc.perform(post("/api/v1/payments")
                        .header("Idempotency-Key", "k-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inquiryId\":10}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));

        mockMvc.perform(get("/api/v1/payments/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));

        mockMvc.perform(get("/api/v1/support/payments/PAY-1"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
    }

    @Test
    void customerJwt_CanUseInquiryPaymentAndHistoryEndpoints_ButForbiddenOnSupportSearch() throws Exception {
        Customer customer = Customer.builder()
                .id(42L)
                .role(Role.CUSTOMER)
                .fullName("Omar")
                .phoneNumber("01012345678")
                .email("omar@example.com")
                .passwordHash("hash")
                .build();
        stubJwt("cust-token", new CustomUserDetails(customer));

        BillInquiryResponse inquiryResponse = new BillInquiryResponse(
                10L, 1L, "ELECTROCO", "ElectroCo", 11L, "Electricity",
                Map.of("meterNumber", "10000001"), "Ahmed",
                new BigDecimal("100.00"), new BigDecimal("2.50"), new BigDecimal("102.50"),
                "EGP", NOW, NOW.plusSeconds(300)
        );
        when(paymentService.createInquiry(eq(42L), any())).thenReturn(inquiryResponse);
        when(paymentService.getInquiry(42L, 10L)).thenReturn(inquiryResponse);
        when(paymentService.pay(eq(42L), eq("idem-1"), any())).thenReturn(samplePayment("PAY-CUST-1"));
        when(paymentService.getCustomerPayments(42L, 0, 20)).thenReturn(
                new PagedPaymentResponse(List.of(samplePayment("PAY-CUST-1")), 0, 20, 1, 1, false, false)
        );

        mockMvc.perform(post("/api/v1/inquiries")
                        .header("Authorization", "Bearer cust-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"billerId\":1,\"serviceId\":11,\"inputValues\":{\"meterNumber\":\"10000001\"}}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.inquiryId").value(10));

        mockMvc.perform(get("/api/v1/inquiries/10")
                        .header("Authorization", "Bearer cust-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalAmount").value(102.50));

        mockMvc.perform(post("/api/v1/payments")
                        .header("Authorization", "Bearer cust-token")
                        .header("Idempotency-Key", "idem-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inquiryId\":10}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reference").value("PAY-CUST-1"));

        mockMvc.perform(get("/api/v1/payments/me")
                        .header("Authorization", "Bearer cust-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].reference").value("PAY-CUST-1"));

        mockMvc.perform(get("/api/v1/support/payments/PAY-1")
                        .header("Authorization", "Bearer cust-token"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));
    }

    @Test
    void customerJwt_CrossCustomerInquiryMissingIdempotencyKeyAndConflict_Return403_400_409() throws Exception {
        Customer customer = Customer.builder()
                .id(42L)
                .role(Role.CUSTOMER)
                .fullName("Omar")
                .phoneNumber("01012345678")
                .email("omar@example.com")
                .passwordHash("hash")
                .build();
        stubJwt("cust-token-err", new CustomUserDetails(customer));

        when(paymentService.getInquiry(42L, 999L))
                .thenThrow(new AccessDeniedException("Customers can only access their own bill inquiries"));
        when(paymentService.pay(eq(42L), isNull(), any()))
                .thenThrow(new InvalidRequestException("Idempotency-Key header is required"));
        when(paymentService.pay(eq(42L), eq("dup-key"), any()))
                .thenThrow(new BusinessConflictException("IDEMPOTENCY_KEY_CONFLICT", "Payload mismatch"));

        mockMvc.perform(get("/api/v1/inquiries/999")
                        .header("Authorization", "Bearer cust-token-err"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));

        mockMvc.perform(post("/api/v1/payments")
                        .header("Authorization", "Bearer cust-token-err")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inquiryId\":10}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_REQUEST"));

        mockMvc.perform(post("/api/v1/payments")
                        .header("Authorization", "Bearer cust-token-err")
                        .header("Idempotency-Key", "dup-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inquiryId\":10}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_CONFLICT"));
    }

    @Test
    void supportJwt_Gets200WithTransitionsAndLedgerEntriesAnd404OnMissing_ForbiddenOnCustomerEndpoints()
            throws Exception {
        SupportAccount support = SupportAccount.builder()
                .id(99L)
                .role(Role.SUPPORT)
                .fullName("Support Staff")
                .phoneNumber("01112345678")
                .email("support@paylink.eg")
                .passwordHash("hash")
                .build();
        stubJwt("support-token", new CustomUserDetails(support));

        SupportPaymentDetailResponse detail = new SupportPaymentDetailResponse(
                samplePayment("PAY-SUP-1"),
                List.of(new PaymentTransitionResponse(
                        1L, PaymentStatus.SENT_TO_BILLER, PaymentStatus.COMPLETED,
                        "PAYMENT_STATE_TRANSITION", "Confirmed", "{\"token\":\"***MASKED***\"}", NOW
                )),
                List.of(new LedgerEntryResponse(
                        50L, 10L, 100L, TransactionType.CHARGE, BalanceBucket.HELD,
                        null, new BigDecimal("-102.50"), "Capture", NOW
                ))
        );
        when(paymentService.getSupportPaymentDetails("PAY-SUP-1")).thenReturn(detail);
        when(paymentService.getSupportPaymentDetails("PAY-UNKNOWN"))
                .thenThrow(new ResourceNotFoundException("Payment not found: PAY-UNKNOWN"));

        mockMvc.perform(get("/api/v1/support/payments/PAY-SUP-1")
                        .header("Authorization", "Bearer support-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payment.reference").value("PAY-SUP-1"))
                .andExpect(jsonPath("$.transitions[0].billerResponse").value("{\"token\":\"***MASKED***\"}"))
                .andExpect(jsonPath("$.ledgerEntries[0].entryType").value("CHARGE"));

        mockMvc.perform(get("/api/v1/support/payments/PAY-UNKNOWN")
                        .header("Authorization", "Bearer support-token"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("RESOURCE_NOT_FOUND"));

        mockMvc.perform(post("/api/v1/payments")
                        .header("Authorization", "Bearer support-token")
                        .header("Idempotency-Key", "k-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inquiryId\":10}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));
    }

    @Test
    void adminJwt_CanQuerySupportPaymentDetails() throws Exception {
        AdminAccount admin = AdminAccount.builder()
                .id(1L)
                .role(Role.ADMIN)
                .fullName("Admin User")
                .phoneNumber("01212345678")
                .email("admin@paylink.eg")
                .passwordHash("hash")
                .build();
        stubJwt("admin-token", new CustomUserDetails(admin));

        when(paymentService.getSupportPaymentDetails("PAY-ADM-1")).thenReturn(
                new SupportPaymentDetailResponse(samplePayment("PAY-ADM-1"), List.of(), List.of())
        );

        mockMvc.perform(get("/api/v1/support/payments/PAY-ADM-1")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payment.reference").value("PAY-ADM-1"));
    }

    @Test
    void agentJwt_ForbiddenOnSupportPaymentDetails() throws Exception {
        Agent agent = Agent.builder()
                .id(77L)
                .role(Role.AGENT)
                .fullName("Agent User")
                .phoneNumber("01512345678")
                .email("agent@paylink.eg")
                .passwordHash("hash")
                .build();
        stubJwt("agent-token", new CustomUserDetails(agent));

        mockMvc.perform(get("/api/v1/support/payments/PAY-AGT-1")
                        .header("Authorization", "Bearer agent-token"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));
    }

    private void stubJwt(String token, CustomUserDetails userDetails) {
        when(jwtTokenProvider.validateAccessToken(token)).thenReturn(true);
        when(jwtTokenProvider.extractPhoneNumber(token)).thenReturn(userDetails.getUsername());
        when(customUserDetailsService.loadUserByUsername(userDetails.getUsername())).thenReturn(userDetails);
    }

    private PaymentResponse samplePayment(String ref) {
        return new PaymentResponse(
                100L, ref, 10L, 42L, 1L, 11L,
                Map.of("meterNumber", "10000001"),
                new BigDecimal("100.00"), new BigDecimal("2.50"), new BigDecimal("102.50"),
                "EGP", PaymentStatus.COMPLETED, null, "EC-1", null, NOW, NOW
        );
    }
}
