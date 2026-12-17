package com.paylink.fee.controller;

import com.paylink.authentication.config.SecurityConfig;
import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.authentication.security.CustomUserDetailsService;
import com.paylink.authentication.security.JwtAuthenticationFilter;
import com.paylink.authentication.security.JwtTokenProvider;
import com.paylink.common.exception.GlobalExceptionHandler;
import com.paylink.common.model.AuditLog;
import com.paylink.common.service.AuditService;
import com.paylink.fee.model.Promotion;
import com.paylink.fee.repository.FeeRuleRepository;
import com.paylink.fee.repository.PromotionRepository;
import com.paylink.fee.service.FeeServiceImpl;
import com.paylink.fee.strategy.FixedFeeStrategy;
import com.paylink.fee.strategy.PercentageFeeStrategy;
import com.paylink.fee.strategy.TieredFeeStrategy;
import com.paylink.wallet.model.AdminAccount;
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
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = AdminPromotionController.class)
@Import({
        SecurityConfig.class,
        JwtAuthenticationFilter.class,
        GlobalExceptionHandler.class,
        FeeServiceImpl.class,
        FixedFeeStrategy.class,
        PercentageFeeStrategy.class,
        TieredFeeStrategy.class,
        AdminPromotionControllerSecurityTest.DisableDuplicateJwtFilterRegistration.class
})
class AdminPromotionControllerSecurityTest {

    @TestConfiguration
    static class DisableDuplicateJwtFilterRegistration {
        @Bean
        FilterRegistrationBean<JwtAuthenticationFilter> jwtFilterRegistration(JwtAuthenticationFilter filter) {
            FilterRegistrationBean<JwtAuthenticationFilter> registration = new FilterRegistrationBean<>(filter);
            registration.setEnabled(false);
            return registration;
        }
    }

    private static final String VALID_PROMO_JSON = """
            {
              "billerId": 1,
              "description": "Ramadan Zero Fee Campaign",
              "startDate": "2026-12-10",
              "endDate": "2026-12-25",
              "active": true,
              "reason": "Seasonal promotion"
            }
            """;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private FeeRuleRepository feeRuleRepository;

    @MockitoBean
    private PromotionRepository promotionRepository;

    @MockitoBean
    private AuditService auditService;

    @MockitoBean
    private JwtTokenProvider jwtTokenProvider;

    @MockitoBean
    private CustomUserDetailsService customUserDetailsService;

    @Test
    void unauthenticatedRequests_Return401Unauthorized() throws Exception {
        mockMvc.perform(post("/api/v1/admin/promotions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_PROMO_JSON))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));

        mockMvc.perform(get("/api/v1/admin/promotions"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));

        verifyNoInteractions(promotionRepository, auditService);
    }

    @Test
    void nonAdminRoles_CustomerAndSupportReceive403Forbidden() throws Exception {
        stubCustomerJwt("cust-token");
        stubSupportJwt("support-token");

        for (String token : List.of("cust-token", "support-token")) {
            mockMvc.perform(post("/api/v1/admin/promotions")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(VALID_PROMO_JSON))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));

            mockMvc.perform(get("/api/v1/admin/promotions")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));
        }

        verifyNoInteractions(promotionRepository, auditService);
    }

    @Test
    void adminJwt_CreatePromotionPersistsAndAuditsTrueAdminUserId() throws Exception {
        stubAdminJwt("admin-token", 77L, "01012345678");

        when(promotionRepository.save(any(Promotion.class))).thenAnswer(inv -> {
            Promotion p = inv.getArgument(0);
            p.setId(55L);
            p.setCreatedAt(Instant.parse("2026-12-16T10:00:00Z"));
            return p;
        });
        when(auditService.record(eq(77L), eq("CREATE_PROMOTION"), eq("PROMOTION"), eq(55L),
                isNull(), anyMap(), eq("Seasonal promotion")))
                .thenReturn(AuditLog.builder().build());

        mockMvc.perform(post("/api/v1/admin/promotions")
                        .header("Authorization", "Bearer admin-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_PROMO_JSON))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(55))
                .andExpect(jsonPath("$.billerId").value(1))
                .andExpect(jsonPath("$.description").value("Ramadan Zero Fee Campaign"))
                .andExpect(jsonPath("$.active").value(true));

        // Explicitly verifies true userId (77L) was recorded, NOT the phone number parsed as Long
        verify(auditService).record(
                eq(77L), eq("CREATE_PROMOTION"), eq("PROMOTION"), eq(55L),
                isNull(), anyMap(), eq("Seasonal promotion")
        );
    }

    @Test
    void adminJwt_InvalidDateRangeEndDateBeforeStartDate_Returns400BadRequestWithoutAuditing() throws Exception {
        stubAdminJwt("admin-token", 77L, "01012345678");

        String invalidRangeJson = """
                {
                  "billerId": 1,
                  "description": "Backwards Dates",
                  "startDate": "2026-12-25",
                  "endDate": "2026-12-10",
                  "active": true,
                  "reason": "Invalid test"
                }
                """;

        mockMvc.perform(post("/api/v1/admin/promotions")
                        .header("Authorization", "Bearer admin-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidRangeJson))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value("endDate must not be before startDate"));

        verifyNoInteractions(promotionRepository, auditService);
    }

    @Test
    void adminJwt_MissingRequiredRequestFields_Returns400ValidationError() throws Exception {
        stubAdminJwt("admin-token", 77L, "01012345678");

        String missingFieldsJson = """
                {
                  "description": "Missing biller and dates"
                }
                """;

        mockMvc.perform(post("/api/v1/admin/promotions")
                        .header("Authorization", "Bearer admin-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(missingFieldsJson))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.details.billerId").exists())
                .andExpect(jsonPath("$.details.startDate").exists())
                .andExpect(jsonPath("$.details.endDate").exists());

        verifyNoInteractions(promotionRepository, auditService);
    }

    @Test
    void adminJwt_GetAllPromotions_Returns200WithMappedList() throws Exception {
        stubAdminJwt("admin-token", 77L, "01012345678");

        when(promotionRepository.findAll()).thenReturn(List.of(
                Promotion.builder()
                        .id(10L)
                        .billerId(1L)
                        .description("Electricity Zero Fee")
                        .startDate(LocalDate.of(2026, 12, 1))
                        .endDate(LocalDate.of(2026, 12, 31))
                        .active(true)
                        .createdAt(Instant.parse("2026-12-01T00:00:00Z"))
                        .build()
        ));

        mockMvc.perform(get("/api/v1/admin/promotions")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(10))
                .andExpect(jsonPath("$[0].billerId").value(1))
                .andExpect(jsonPath("$[0].description").value("Electricity Zero Fee"))
                .andExpect(jsonPath("$[0].active").value(true));
    }

    @Test
    void adminHeaderFallback_WhenPrincipalLacksUserId_ResolvesHeaderAdminId() throws Exception {
        when(promotionRepository.save(any(Promotion.class))).thenAnswer(inv -> {
            Promotion p = inv.getArgument(0);
            p.setId(88L);
            p.setCreatedAt(Instant.parse("2026-12-16T10:00:00Z"));
            return p;
        });

        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                "admin-service-account", null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))
        );

        mockMvc.perform(post("/api/v1/admin/promotions")
                        .with(authentication(auth))
                        .header("X-Admin-User-Id", "901")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_PROMO_JSON))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(88));

        verify(auditService).record(
                eq(901L), eq("CREATE_PROMOTION"), eq("PROMOTION"), eq(88L),
                isNull(), anyMap(), eq("Seasonal promotion")
        );
    }

    private void stubAdminJwt(String token, Long id, String phone) {
        AdminAccount admin = AdminAccount.builder()
                .id(id)
                .role(Role.ADMIN)
                .fullName("Fee Admin")
                .phoneNumber(phone)
                .email("admin@paylink.eg")
                .passwordHash("hash")
                .build();
        stubJwt(token, new CustomUserDetails(admin));
    }

    private void stubCustomerJwt(String token) {
        Customer customer = Customer.builder()
                .id(42L)
                .role(Role.CUSTOMER)
                .fullName("Customer User")
                .phoneNumber("01099999999")
                .email("cust@paylink.eg")
                .passwordHash("hash")
                .build();
        stubJwt(token, new CustomUserDetails(customer));
    }

    private void stubSupportJwt(String token) {
        SupportAccount support = SupportAccount.builder()
                .id(15L)
                .role(Role.SUPPORT)
                .fullName("Support User")
                .phoneNumber("01199999999")
                .email("support@paylink.eg")
                .passwordHash("hash")
                .build();
        stubJwt(token, new CustomUserDetails(support));
    }

    private void stubJwt(String token, CustomUserDetails userDetails) {
        when(jwtTokenProvider.validateAccessToken(token)).thenReturn(true);
        when(jwtTokenProvider.extractPhoneNumber(token)).thenReturn(userDetails.getUsername());
        when(customUserDetailsService.loadUserByUsername(userDetails.getUsername())).thenReturn(userDetails);
    }
}
