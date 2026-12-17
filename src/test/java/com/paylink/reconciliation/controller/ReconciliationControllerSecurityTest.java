package com.paylink.reconciliation.controller;

import com.paylink.authentication.config.SecurityConfig;
import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.authentication.security.CustomUserDetailsService;
import com.paylink.authentication.security.JwtAuthenticationFilter;
import com.paylink.authentication.security.JwtTokenProvider;
import com.paylink.common.exception.BusinessConflictException;
import com.paylink.common.exception.GlobalExceptionHandler;
import com.paylink.common.exception.ResourceNotFoundException;
import com.paylink.reconciliation.dto.ReconciliationItemResponse;
import com.paylink.reconciliation.dto.ReconciliationReportResponse;
import com.paylink.reconciliation.model.ReviewStatus;
import com.paylink.reconciliation.model.SettlementFile;
import com.paylink.reconciliation.model.SettlementFileStatus;
import com.paylink.reconciliation.service.ReconciliationService;
import com.paylink.wallet.model.AdminAccount;
import com.paylink.wallet.model.Agent;
import com.paylink.wallet.model.Customer;
import com.paylink.wallet.model.Role;
import com.paylink.wallet.model.SupportAccount;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = ReconciliationController.class)
@Import({
        SecurityConfig.class,
        JwtAuthenticationFilter.class,
        GlobalExceptionHandler.class,
        ReconciliationControllerSecurityTest.DisableDuplicateJwtFilterRegistration.class
})
class ReconciliationControllerSecurityTest {

    @TestConfiguration
    static class DisableDuplicateJwtFilterRegistration {
        @Bean
        FilterRegistrationBean<JwtAuthenticationFilter> jwtFilterRegistration(JwtAuthenticationFilter filter) {
            FilterRegistrationBean<JwtAuthenticationFilter> registration = new FilterRegistrationBean<>(filter);
            registration.setEnabled(false);
            return registration;
        }
    }

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");
    private static final LocalDate DATE = LocalDate.of(2026, 12, 16);

    private static final String RUN_JSON = """
            {
              "billerId": 1,
              "businessDate": "2026-12-16",
              "content": "reference,biller_reference,meter_number,amount,currency,status,paid_at",
              "fileName": "electroco-2026-12-16.csv",
              "fileType": "CSV"
            }
            """;

    private static final String REVIEW_JSON = """
            {
              "reviewNote": "Checked with biller settlement operations"
            }
            """;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ReconciliationService reconciliationService;

    @MockitoBean
    private JwtTokenProvider jwtTokenProvider;

    @MockitoBean
    private CustomUserDetailsService customUserDetailsService;

    @Test
    void unauthenticatedRequests_AllFourReconciliationEndpointsReturn401() throws Exception {
        mockMvc.perform(post("/api/v1/reconciliation/run")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(RUN_JSON))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));

        mockMvc.perform(get("/api/v1/reconciliation/reports"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/v1/reconciliation/reports/10"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(patch("/api/v1/reconciliation/items/77/review")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(REVIEW_JSON))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(reconciliationService);
    }

    @Test
    void customerAndAgentJwts_Receive403ForbiddenOnAllReconciliationEndpoints() throws Exception {
        stubCustomerJwt("cust-token");
        stubAgentJwt("agent-token");

        for (String token : List.of("cust-token", "agent-token")) {
            mockMvc.perform(post("/api/v1/reconciliation/run")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(RUN_JSON))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));

            mockMvc.perform(get("/api/v1/reconciliation/reports")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));

            mockMvc.perform(get("/api/v1/reconciliation/reports/10")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));

            mockMvc.perform(patch("/api/v1/reconciliation/items/77/review")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(REVIEW_JSON))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));
        }

        verifyNoInteractions(reconciliationService);
    }

    @Test
    void supportJwt_CanRunAcceptedAndFailedSettlementsListAndGetReportsAndReviewItems() throws Exception {
        stubSupportJwt("support-token", 15L);

        SettlementFile acceptedFile = SettlementFile.builder()
                .id(100L).billerId(1L).fileType("CSV").businessDate(DATE)
                .fileName("electroco-2026-12-16.csv").status(SettlementFileStatus.PROCESSED)
                .recordCount(3).createdAt(NOW).build();
        when(reconciliationService.submitSettlement(
                1L, DATE, "reference,biller_reference,meter_number,amount,currency,status,paid_at",
                "electroco-2026-12-16.csv", "CSV"
        )).thenReturn(acceptedFile);

        mockMvc.perform(post("/api/v1/reconciliation/run")
                        .header("Authorization", "Bearer support-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(RUN_JSON))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.settlementFileId").value(100))
                .andExpect(jsonPath("$.status").value("PROCESSED"));

        // Malformed settlement file returns HTTP 422 with status FAILED
        SettlementFile failedFile = SettlementFile.builder()
                .id(101L).billerId(1L).fileType("CSV").businessDate(DATE)
                .status(SettlementFileStatus.FAILED).recordCount(0)
                .errorMessage("Invalid ElectroCo CSV settlement row").createdAt(NOW).processedAt(NOW).build();
        when(reconciliationService.submitSettlement(1L, DATE, "broken", null, null))
                .thenReturn(failedFile);

        mockMvc.perform(post("/api/v1/reconciliation/run")
                        .header("Authorization", "Bearer support-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"billerId\":1,\"businessDate\":\"2026-12-16\",\"content\":\"broken\"}"))
                .andExpect(status().is(422))
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.recordCount").value(0));

        // GET /reports & GET /reports/{id} & 404
        ReconciliationReportResponse report = new ReconciliationReportResponse(
                10L, 100L, DATE, 3, 1, 0, NOW, List.of()
        );
        when(reconciliationService.listReports()).thenReturn(List.of(report));
        when(reconciliationService.getReport(10L)).thenReturn(report);
        when(reconciliationService.getReport(999L))
                .thenThrow(new ResourceNotFoundException("Reconciliation report not found: 999"));

        mockMvc.perform(get("/api/v1/reconciliation/reports")
                        .header("Authorization", "Bearer support-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(10));

        mockMvc.perform(get("/api/v1/reconciliation/reports/10")
                        .header("Authorization", "Bearer support-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matchedCount").value(3));

        mockMvc.perform(get("/api/v1/reconciliation/reports/999")
                        .header("Authorization", "Bearer support-token"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("RESOURCE_NOT_FOUND"));

        // PATCH /items/{itemId}/review -> 200, 404, 409, and 400 validation error
        ReconciliationItemResponse reviewed = new ReconciliationItemResponse(
                77L, 10L, 5L, "PAY-1", "ELC-1", "FAILED", "SUCCESS",
                new BigDecimal("100.00"), new BigDecimal("100.00"),
                "STATUS_MISMATCH", Map.of(), ReviewStatus.REVIEWED, 15L,
                "Checked with biller settlement operations", NOW
        );
        when(reconciliationService.reviewItem(77L, 15L, "Checked with biller settlement operations"))
                .thenReturn(reviewed);
        when(reconciliationService.reviewItem(404L, 15L, "Checked with biller settlement operations"))
                .thenThrow(new ResourceNotFoundException("Reconciliation item not found: 404"));
        when(reconciliationService.reviewItem(78L, 15L, "Checked with biller settlement operations"))
                .thenThrow(new BusinessConflictException(
                        "RECONCILIATION_ITEM_ALREADY_REVIEWED", "Already reviewed"
                ));

        mockMvc.perform(patch("/api/v1/reconciliation/items/77/review")
                        .header("Authorization", "Bearer support-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(REVIEW_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewStatus").value("REVIEWED"))
                .andExpect(jsonPath("$.reviewedBy").value(15));

        verify(reconciliationService).reviewItem(77L, 15L, "Checked with biller settlement operations");

        mockMvc.perform(patch("/api/v1/reconciliation/items/404/review")
                        .header("Authorization", "Bearer support-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(REVIEW_JSON))
                .andExpect(status().isNotFound());

        mockMvc.perform(patch("/api/v1/reconciliation/items/78/review")
                        .header("Authorization", "Bearer support-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(REVIEW_JSON))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("RECONCILIATION_ITEM_ALREADY_REVIEWED"));

        mockMvc.perform(patch("/api/v1/reconciliation/items/77/review")
                        .header("Authorization", "Bearer support-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reviewNote\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    }

    @Test
    void adminJwt_IsAlsoAuthorizedToListReportsAndReviewItems() throws Exception {
        stubAdminJwt("admin-token", 1L);
        when(reconciliationService.listReports()).thenReturn(List.of());
        when(reconciliationService.reviewItem(77L, 1L, "Checked with biller settlement operations"))
                .thenReturn(new ReconciliationItemResponse(
                        77L, 10L, 5L, "PAY-1", "ELC-1", "FAILED", "SUCCESS",
                        new BigDecimal("100.00"), new BigDecimal("100.00"),
                        "STATUS_MISMATCH", Map.of(), ReviewStatus.REVIEWED, 1L,
                        "Checked with biller settlement operations", NOW
                ));

        mockMvc.perform(get("/api/v1/reconciliation/reports")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk());

        mockMvc.perform(patch("/api/v1/reconciliation/items/77/review")
                        .header("Authorization", "Bearer admin-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(REVIEW_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewedBy").value(1));
    }

    private void stubSupportJwt(String token, Long id) {
        SupportAccount support = SupportAccount.builder()
                .id(id).role(Role.SUPPORT).fullName("Support User")
                .phoneNumber("01112345678").email("support@paylink.eg").passwordHash("hash").build();
        stubJwt(token, new CustomUserDetails(support));
    }

    private void stubAdminJwt(String token, Long id) {
        AdminAccount admin = AdminAccount.builder()
                .id(id).role(Role.ADMIN).fullName("Admin User")
                .phoneNumber("01212345678").email("admin@paylink.eg").passwordHash("hash").build();
        stubJwt(token, new CustomUserDetails(admin));
    }

    private void stubCustomerJwt(String token) {
        Customer customer = Customer.builder()
                .id(42L).role(Role.CUSTOMER).fullName("Customer User")
                .phoneNumber("01012345678").email("cust@paylink.eg").passwordHash("hash").build();
        stubJwt(token, new CustomUserDetails(customer));
    }

    private void stubAgentJwt(String token) {
        Agent agent = Agent.builder()
                .id(77L).role(Role.AGENT).fullName("Agent User")
                .phoneNumber("01512345678").email("agent@paylink.eg").passwordHash("hash").build();
        stubJwt(token, new CustomUserDetails(agent));
    }

    private void stubJwt(String token, CustomUserDetails userDetails) {
        when(jwtTokenProvider.validateAccessToken(token)).thenReturn(true);
        when(jwtTokenProvider.extractPhoneNumber(token)).thenReturn(userDetails.getUsername());
        when(customUserDetailsService.loadUserByUsername(userDetails.getUsername())).thenReturn(userDetails);
    }
}
