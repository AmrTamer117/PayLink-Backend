package com.paylink;

import com.paylink.biller.controller.CatalogController;
import com.paylink.biller.dto.request.CreateBillerRequest;
import com.paylink.biller.dto.request.CreateServiceRequest;
import com.paylink.biller.dto.request.UpdateBillerRequest;
import com.paylink.biller.dto.response.BillerDetailResponse;
import com.paylink.biller.dto.response.CategorizedBillersResponse;
import com.paylink.biller.dto.response.ServiceResponse;
import com.paylink.biller.exception.CatalogConflictException;
import com.paylink.biller.exception.CatalogExceptionHandler;
import com.paylink.biller.exception.CatalogNotFoundException;
import com.paylink.biller.service.CatalogService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class CatalogControllerTest {

    private MockMvc mockMvc;

    @Mock
    private CatalogService catalogService;

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();

        CatalogController controller = new CatalogController(catalogService);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new CatalogExceptionHandler())
                .setValidator(validator)
                .build();
    }

    // =========================================================================
    // Customer Endpoints (FR-7)
    // =========================================================================

    @Test
    void getActiveBillers_Returns200() throws Exception {
        when(catalogService.listActiveBillers(null))
                .thenReturn(new CategorizedBillersResponse(0, Map.of(), List.of()));

        mockMvc.perform(get("/api/v1/billers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCount").value(0));
    }

    @Test
    void getActiveBillerById_WhenActive_Returns200() throws Exception {
        BillerDetailResponse detail = new BillerDetailResponse(
                1L, "ELECTROCO", "ElectroCo", "Electricity", "SYNC", 10, "ACTIVE", List.of()
        );
        when(catalogService.getActiveBillerDetails(1L)).thenReturn(detail);

        mockMvc.perform(get("/api/v1/billers/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("ELECTROCO"))
                .andExpect(jsonPath("$.status").value("ACTIVE"));
    }

    @Test
    void getActiveBillerById_WhenDisabled_Returns404() throws Exception {
        when(catalogService.getActiveBillerDetails(99L))
                .thenThrow(new CatalogNotFoundException("Active biller not found with id: 99"));

        mockMvc.perform(get("/api/v1/billers/99"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("CATALOG_NOT_FOUND"));
    }

    // =========================================================================
    // Admin Endpoints & Security Metadata (FR-6)
    // =========================================================================

    @Test
    void adminEndpoints_HaveAdminRolePreAuthorize() throws NoSuchMethodException {
        List<Method> adminMethods = List.of(
                CatalogController.class.getMethod("createBiller", CreateBillerRequest.class),
                CatalogController.class.getMethod("updateBiller", Long.class, UpdateBillerRequest.class),
                CatalogController.class.getMethod("disableBiller", Long.class, String.class),
                CatalogController.class.getMethod("addService", Long.class, CreateServiceRequest.class),
                CatalogController.class.getMethod("disableService", Long.class, String.class)
        );

        for (Method method : adminMethods) {
            PreAuthorize preAuthorize = method.getAnnotation(PreAuthorize.class);
            assertThat(preAuthorize)
                    .as("Method %s must be secured with @PreAuthorize", method.getName())
                    .isNotNull();
            assertThat(preAuthorize.value()).isEqualTo("hasRole('ADMIN')");
        }
    }

    @Test
    void createBiller_ValidRequest_Returns201Created() throws Exception {
        BillerDetailResponse res = new BillerDetailResponse(
                1L, "NETCO", "NetCo", "Internet", "BATCH", 10, "ACTIVE", List.of()
        );
        when(catalogService.createBiller(any())).thenReturn(res);

        String payload = """
                {
                  "code": "NETCO",
                  "name": "NetCo",
                  "category": "Internet",
                  "integrationType": "BATCH",
                  "timeoutSeconds": 10,
                  "services": [],
                  "reason": "Add NetCo"
                }
                """;

        mockMvc.perform(post("/api/v1/admin/billers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("NETCO"));
    }

    @Test
    void createBiller_BlankRequiredFields_Returns400BadRequest() throws Exception {
        String invalidPayload = """
                {
                  "code": "",
                  "name": "",
                  "category": "",
                  "integrationType": "",
                  "timeoutSeconds": 0,
                  "services": []
                }
                """;

        mockMvc.perform(post("/api/v1/admin/billers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidPayload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.fieldErrors.code").exists());
    }

    @Test
    void updateBiller_ValidRequest_Returns200() throws Exception {
        BillerDetailResponse res = new BillerDetailResponse(
                1L, "ELECTROCO", "ElectroCo Updated", "Electricity", "SYNC", 10, "ACTIVE", List.of()
        );
        when(catalogService.updateBiller(eq(1L), any())).thenReturn(res);

        String payload = """
                {
                  "code": "ELECTROCO",
                  "name": "ElectroCo Updated",
                  "category": "Electricity",
                  "integrationType": "SYNC",
                  "timeoutSeconds": 10,
                  "reason": "Update name"
                }
                """;

        mockMvc.perform(put("/api/v1/admin/billers/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("ElectroCo Updated"));
    }

    @Test
    void disableBiller_AlreadyDisabled_Returns409Conflict() throws Exception {
        when(catalogService.disableBiller(eq(1L), any()))
                .thenThrow(new CatalogConflictException("Biller is already disabled: AQUACO"));

        mockMvc.perform(patch("/api/v1/admin/billers/1/disable"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("CATALOG_CONFLICT"));
    }

    @Test
    void addService_ValidRequest_Returns201Created() throws Exception {
        ServiceResponse res = new ServiceResponse(
                10L, "Water Bill", new BigDecimal("5.00"), new BigDecimal("5000.00"), "ACTIVE", List.of()
        );
        when(catalogService.addService(eq(1L), any())).thenReturn(res);

        String payload = """
                {
                  "name": "Water Bill",
                  "minAmount": 5.00,
                  "maxAmount": 5000.00,
                  "inputFields": [],
                  "reason": "Add service"
                }
                """;

        mockMvc.perform(post("/api/v1/admin/billers/1/services")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("Water Bill"));
    }

    @Test
    void disableService_ValidRequest_Returns200() throws Exception {
        ServiceResponse res = new ServiceResponse(
                10L, "Water Bill", new BigDecimal("5.00"), new BigDecimal("5000.00"), "DISABLED", List.of()
        );
        when(catalogService.disableService(eq(10L), any())).thenReturn(res);

        mockMvc.perform(patch("/api/v1/admin/services/10/disable"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISABLED"));
    }
}