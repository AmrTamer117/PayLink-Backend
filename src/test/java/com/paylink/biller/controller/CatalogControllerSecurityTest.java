package com.paylink.biller.controller;

import com.paylink.authentication.config.SecurityConfig;
import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.authentication.security.CustomUserDetailsService;
import com.paylink.authentication.security.JwtAuthenticationFilter;
import com.paylink.authentication.security.JwtTokenProvider;
import com.paylink.biller.dto.response.BillerDetailResponse;
import com.paylink.biller.dto.response.BillerSummaryResponse;
import com.paylink.biller.dto.response.CategorizedBillersResponse;
import com.paylink.biller.dto.response.InputFieldResponse;
import com.paylink.biller.dto.response.ServiceResponse;
import com.paylink.biller.exception.CatalogConflictException;
import com.paylink.biller.exception.CatalogExceptionHandler;
import com.paylink.biller.exception.CatalogNotFoundException;
import com.paylink.biller.exception.CatalogValidationException;
import com.paylink.biller.service.CatalogService;
import com.paylink.common.exception.GlobalExceptionHandler;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = CatalogController.class)
@Import({
        SecurityConfig.class,
        JwtAuthenticationFilter.class,
        CatalogExceptionHandler.class,
        GlobalExceptionHandler.class,
        CatalogControllerSecurityTest.DisableDuplicateJwtFilterRegistration.class
})
class CatalogControllerSecurityTest {

    @TestConfiguration
    static class DisableDuplicateJwtFilterRegistration {
        @Bean
        FilterRegistrationBean<JwtAuthenticationFilter> jwtFilterRegistration(JwtAuthenticationFilter filter) {
            FilterRegistrationBean<JwtAuthenticationFilter> registration = new FilterRegistrationBean<>(filter);
            registration.setEnabled(false);
            return registration;
        }
    }

    private static final String CREATE_BILLER_JSON = """
            {
              "code": "GASCO",
              "name": "GasCo",
              "category": "Gas",
              "integrationType": "SYNC",
              "timeoutSeconds": 10,
              "services": [],
              "reason": "Onboard GasCo"
            }
            """;

    private static final String UPDATE_BILLER_JSON = """
            {
              "code": "ELECTROCO",
              "name": "ElectroCo Egypt",
              "category": "Electricity",
              "integrationType": "SYNC",
              "timeoutSeconds": 10,
              "reason": "Rename biller"
            }
            """;

    private static final String CREATE_SERVICE_JSON = """
            {
              "name": "Prepaid Meter",
              "minAmount": 10.00,
              "maxAmount": 5000.00,
              "inputFields": [],
              "reason": "Add prepaid service"
            }
            """;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private CatalogService catalogService;

    @MockitoBean
    private JwtTokenProvider jwtTokenProvider;

    @MockitoBean
    private CustomUserDetailsService customUserDetailsService;

    @Test
    void unauthenticatedRequests_AllCatalogEndpointsReturn401() throws Exception {
        mockMvc.perform(get("/api/v1/billers"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));

        mockMvc.perform(get("/api/v1/billers/1"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/admin/billers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE_BILLER_JSON))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(put("/api/v1/admin/billers/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(UPDATE_BILLER_JSON))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(patch("/api/v1/admin/billers/1/disable"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/admin/billers/1/services")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE_SERVICE_JSON))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(patch("/api/v1/admin/services/10/disable"))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(catalogService);
    }

    @Test
    void customerJwt_CanBrowseActiveBillersAndDetailsWithCategoryFilter_AndHiddenDisabledReturns404() throws Exception {
        stubCustomerJwt("cust-token");

        BillerSummaryResponse summary = new BillerSummaryResponse(
                1L, "ELECTROCO", "ElectroCo", "Electricity", "SYNC", 10, "ACTIVE"
        );
        when(catalogService.listActiveBillers("Electricity")).thenReturn(
                new CategorizedBillersResponse(1, Map.of("Electricity", List.of(summary)), List.of(summary))
        );

        ServiceResponse svc = new ServiceResponse(
                11L, "Electricity Bill", new BigDecimal("5.00"), new BigDecimal("10000.00"), "ACTIVE",
                List.of(
                        new InputFieldResponse(1L, "meterNumber", "Meter Number", "STRING", true, "^[0-9]{10}$", 1),
                        new InputFieldResponse(2L, "notes", "Notes", "STRING", false, null, 2)
                )
        );
        when(catalogService.getActiveBillerDetails(1L)).thenReturn(new BillerDetailResponse(
                1L, "ELECTROCO", "ElectroCo", "Electricity", "SYNC", 10, "ACTIVE", List.of(svc)
        ));
        when(catalogService.getActiveBillerDetails(99L))
                .thenThrow(new CatalogNotFoundException("Active biller not found with id: 99"));

        mockMvc.perform(get("/api/v1/billers")
                        .param("category", "Electricity")
                        .header("Authorization", "Bearer cust-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCount").value(1))
                .andExpect(jsonPath("$.billers[0].code").value("ELECTROCO"))
                .andExpect(jsonPath("$.billers[0].status").value("ACTIVE"));

        mockMvc.perform(get("/api/v1/billers/1")
                        .header("Authorization", "Bearer cust-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.services[0].inputFields[0].fieldName").value("meterNumber"))
                .andExpect(jsonPath("$.services[0].inputFields[0].displayOrder").value(1))
                .andExpect(jsonPath("$.services[0].inputFields[1].fieldName").value("notes"))
                .andExpect(jsonPath("$.services[0].inputFields[1].displayOrder").value(2));

        mockMvc.perform(get("/api/v1/billers/99")
                        .header("Authorization", "Bearer cust-token"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("CATALOG_NOT_FOUND"));
    }

    @Test
    void nonAdminRoles_CustomerAndSupportReceive403OnAllAdminCatalogEndpoints() throws Exception {
        stubCustomerJwt("cust-403-token");
        stubSupportJwt("support-403-token");

        for (String token : List.of("cust-403-token", "support-403-token")) {
            mockMvc.perform(post("/api/v1/admin/billers")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(CREATE_BILLER_JSON))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));

            mockMvc.perform(put("/api/v1/admin/billers/1")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(UPDATE_BILLER_JSON))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));

            mockMvc.perform(patch("/api/v1/admin/billers/1/disable")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));

            mockMvc.perform(post("/api/v1/admin/billers/1/services")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(CREATE_SERVICE_JSON))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));

            mockMvc.perform(patch("/api/v1/admin/services/10/disable")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));
        }

        verifyNoInteractions(catalogService);
    }

    @Test
    void adminJwt_CanExecuteAllFiveAdminCatalogEndpointsAndReceiveValidationAndConflictErrors() throws Exception {
        stubAdminJwt("admin-token");

        BillerDetailResponse createdBiller = new BillerDetailResponse(
                5L, "GASCO", "GasCo", "Gas", "SYNC", 10, "ACTIVE", List.of()
        );
        BillerDetailResponse updatedBiller = new BillerDetailResponse(
                1L, "ELECTROCO", "ElectroCo Egypt", "Electricity", "SYNC", 10, "ACTIVE", List.of()
        );
        BillerDetailResponse disabledBiller = new BillerDetailResponse(
                1L, "ELECTROCO", "ElectroCo", "Electricity", "SYNC", 10, "DISABLED", List.of()
        );
        ServiceResponse createdService = new ServiceResponse(
                20L, "Prepaid Meter", new BigDecimal("10.00"), new BigDecimal("5000.00"), "ACTIVE", List.of()
        );
        ServiceResponse disabledService = new ServiceResponse(
                20L, "Prepaid Meter", new BigDecimal("10.00"), new BigDecimal("5000.00"), "DISABLED", List.of()
        );

        when(catalogService.createBiller(any())).thenReturn(createdBiller);
        when(catalogService.updateBiller(eq(1L), any())).thenReturn(updatedBiller);
        when(catalogService.disableBiller(1L, "Maintenance")).thenReturn(disabledBiller);
        when(catalogService.addService(eq(1L), any())).thenReturn(createdService);
        when(catalogService.disableService(20L, "Deprecated")).thenReturn(disabledService);

        mockMvc.perform(post("/api/v1/admin/billers")
                        .header("Authorization", "Bearer admin-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE_BILLER_JSON))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("GASCO"));

        mockMvc.perform(put("/api/v1/admin/billers/1")
                        .header("Authorization", "Bearer admin-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(UPDATE_BILLER_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("ElectroCo Egypt"));

        mockMvc.perform(patch("/api/v1/admin/billers/1/disable")
                        .param("reason", "Maintenance")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISABLED"));

        mockMvc.perform(post("/api/v1/admin/billers/1/services")
                        .header("Authorization", "Bearer admin-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE_SERVICE_JSON))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("Prepaid Meter"));

        mockMvc.perform(patch("/api/v1/admin/services/20/disable")
                        .param("reason", "Deprecated")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISABLED"));

        verify(catalogService).disableBiller(1L, "Maintenance");
        verify(catalogService).disableService(20L, "Deprecated");

        // Duplicate code validation error -> 400 with fieldErrors
        when(catalogService.createBiller(any())).thenThrow(new CatalogValidationException(
                "Biller uniqueness validation failed",
                Map.of("code", "Biller code 'GASCO' already exists")
        ));
        mockMvc.perform(post("/api/v1/admin/billers")
                        .header("Authorization", "Bearer admin-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE_BILLER_JSON))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("CATALOG_VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors.code").value("Biller code 'GASCO' already exists"));

        // Conflict when disabling already disabled service -> 409
        when(catalogService.disableService(20L, null))
                .thenThrow(new CatalogConflictException("Service is already disabled: Prepaid Meter"));
        mockMvc.perform(patch("/api/v1/admin/services/20/disable")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("CATALOG_CONFLICT"));
    }

    private void stubCustomerJwt(String token) {
        Customer customer = Customer.builder()
                .id(42L)
                .role(Role.CUSTOMER)
                .fullName("Customer User")
                .phoneNumber("01012345678")
                .email("customer@paylink.eg")
                .passwordHash("hash")
                .build();
        stubJwt(token, new CustomUserDetails(customer));
    }

    private void stubSupportJwt(String token) {
        SupportAccount support = SupportAccount.builder()
                .id(15L)
                .role(Role.SUPPORT)
                .fullName("Support User")
                .phoneNumber("01112345678")
                .email("support@paylink.eg")
                .passwordHash("hash")
                .build();
        stubJwt(token, new CustomUserDetails(support));
    }

    private void stubAdminJwt(String token) {
        AdminAccount admin = AdminAccount.builder()
                .id(1L)
                .role(Role.ADMIN)
                .fullName("Admin User")
                .phoneNumber("01212345678")
                .email("admin@paylink.eg")
                .passwordHash("hash")
                .build();
        stubJwt(token, new CustomUserDetails(admin));
    }

    private void stubJwt(String token, CustomUserDetails userDetails) {
        when(jwtTokenProvider.validateAccessToken(token)).thenReturn(true);
        when(jwtTokenProvider.extractPhoneNumber(token)).thenReturn(userDetails.getUsername());
        when(customUserDetailsService.loadUserByUsername(userDetails.getUsername())).thenReturn(userDetails);
    }
}
