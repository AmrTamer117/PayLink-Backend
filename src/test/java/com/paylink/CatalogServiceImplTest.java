package com.paylink;

import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.biller.dto.request.CreateBillerRequest;
import com.paylink.biller.dto.request.CreateServiceRequest;
import com.paylink.biller.dto.request.InputFieldRequest;
import com.paylink.biller.dto.request.UpdateBillerRequest;
import com.paylink.biller.dto.response.BillerDetailResponse;
import com.paylink.biller.dto.response.CategorizedBillersResponse;
import com.paylink.biller.dto.response.InputFieldResponse;
import com.paylink.biller.dto.response.ServiceResponse;
import com.paylink.biller.exception.CatalogConflictException;
import com.paylink.biller.exception.CatalogNotFoundException;
import com.paylink.biller.exception.CatalogValidationException;
import com.paylink.biller.model.Biller;
import com.paylink.biller.model.BillerService;
import com.paylink.biller.model.BillerStatus;
import com.paylink.biller.model.InputField;
import com.paylink.biller.model.ProcessingMode;
import com.paylink.biller.repository.BillerRepository;
import com.paylink.biller.repository.BillerServiceRepository;
import com.paylink.biller.service.impl.CatalogServiceImpl;
import com.paylink.common.service.AuditService;
import com.paylink.wallet.model.AdminAccount;
import com.paylink.wallet.model.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CatalogServiceImplTest {

    @Mock
    private BillerRepository billerRepository;

    @Mock
    private BillerServiceRepository billerServiceRepository;

    @Mock
    private AuditService auditService;

    private CatalogServiceImpl catalogService;

    @BeforeEach
    void setUp() {
        catalogService = new CatalogServiceImpl(billerRepository, billerServiceRepository, auditService);
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    // =========================================================================
    // Admin Biller Management Tests (FR-6, FR-25)
    // =========================================================================

    @Test
    void createBiller_Success_SavesWithServicesAndAudits() {
        InputFieldRequest meterField = new InputFieldRequest(
                "meterNumber", "Meter Number", "STRING", true, "^[0-9]{10}$", 1
        );
        CreateServiceRequest serviceReq = new CreateServiceRequest(
                "Electricity Bill", new BigDecimal("5.00"), new BigDecimal("10000.00"), List.of(meterField), null
        );
        CreateBillerRequest request = new CreateBillerRequest(
                "electroco", "ElectroCo", "Electricity", "sync", 10, List.of(serviceReq), "Initial setup"
        );

        when(billerRepository.existsByCodeIgnoreCase("electroco")).thenReturn(false);
        when(billerRepository.existsByNameIgnoreCase("ElectroCo")).thenReturn(false);
        when(billerRepository.save(any(Biller.class))).thenAnswer(inv -> {
            Biller b = inv.getArgument(0);
            b.setId(1L);
            return b;
        });
        when(billerServiceRepository.save(any(BillerService.class))).thenAnswer(inv -> {
            BillerService s = inv.getArgument(0);
            s.setId(10L);
            return s;
        });

        BillerDetailResponse response = catalogService.createBiller(request);

        assertThat(response.id()).isEqualTo(1L);
        assertThat(response.code()).isEqualTo("ELECTROCO");
        assertThat(response.integrationType()).isEqualTo("SYNC");
        assertThat(response.status()).isEqualTo("ACTIVE");
        assertThat(response.services()).hasSize(1);
        assertThat(response.services().get(0).inputFields()).hasSize(1);

        verify(auditService).record(
                any(), eq("CREATE_BILLER"), eq("BILLER"), eq(1L), isNull(), anyMap(), eq("Initial setup")
        );
    }

    @Test
    void createBiller_DuplicateCode_ThrowsValidationAndDoesNotSaveOrAudit() {
        CreateBillerRequest request = new CreateBillerRequest(
                "ELECTROCO", "New Name", "Electricity", "SYNC", 10, List.of(), null
        );

        when(billerRepository.existsByCodeIgnoreCase("ELECTROCO")).thenReturn(true);
        when(billerRepository.existsByNameIgnoreCase("New Name")).thenReturn(false);

        assertThatThrownBy(() -> catalogService.createBiller(request))
                .isInstanceOf(CatalogValidationException.class)
                .satisfies(ex -> assertThat(((CatalogValidationException) ex).getFieldErrors()).containsKey("code"));

        verify(billerRepository, never()).save(any());
        verify(auditService, never()).record(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void createBiller_DuplicateName_ThrowsValidationAndDoesNotSaveOrAudit() {
        CreateBillerRequest request = new CreateBillerRequest(
                "AQUA", "AquaCo", "Water", "SYNC", 10, List.of(), null
        );

        when(billerRepository.existsByCodeIgnoreCase("AQUA")).thenReturn(false);
        when(billerRepository.existsByNameIgnoreCase("AquaCo")).thenReturn(true);

        assertThatThrownBy(() -> catalogService.createBiller(request))
                .isInstanceOf(CatalogValidationException.class)
                .satisfies(ex -> assertThat(((CatalogValidationException) ex).getFieldErrors()).containsKey("name"));

        verify(billerRepository, never()).save(any());
        verify(auditService, never()).record(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void createBiller_InvalidIntegrationType_ThrowsValidation() {
        CreateBillerRequest request = new CreateBillerRequest(
                "TEST", "TestBiller", "Other", "FTP", 10, List.of(), null
        );

        when(billerRepository.existsByCodeIgnoreCase("TEST")).thenReturn(false);
        when(billerRepository.existsByNameIgnoreCase("TestBiller")).thenReturn(false);

        assertThatThrownBy(() -> catalogService.createBiller(request))
                .isInstanceOf(CatalogValidationException.class)
                .satisfies(ex -> assertThat(((CatalogValidationException) ex).getFieldErrors())
                        .containsKey("integrationType"));
    }

    @Test
    void updateBiller_Success_UpdatesFieldsAndRecordsOldAndNewSnapshots() {
        Biller existing = activeBiller(1L, "ELECTROCO", "ElectroCo", "Electricity");
        UpdateBillerRequest request = new UpdateBillerRequest(
                "ELECTROCO_V2", "ElectroCo Egypt", "Electricity", "SYNC", 15, "API upgrade"
        );

        when(billerRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(billerRepository.existsByCodeIgnoreCaseAndIdNot("ELECTROCO_V2", 1L)).thenReturn(false);
        when(billerRepository.existsByNameIgnoreCaseAndIdNot("ElectroCo Egypt", 1L)).thenReturn(false);
        when(billerRepository.save(any(Biller.class))).thenAnswer(inv -> inv.getArgument(0));
        when(billerServiceRepository.findAllByBillerIdAndStatusOrderByIdAsc(1L, BillerStatus.ACTIVE))
                .thenReturn(List.of());

        BillerDetailResponse updated = catalogService.updateBiller(1L, request);

        assertThat(updated.code()).isEqualTo("ELECTROCO_V2");
        assertThat(updated.name()).isEqualTo("ElectroCo Egypt");
        assertThat(updated.timeoutSeconds()).isEqualTo(15);
        verify(auditService).record(
                any(), eq("UPDATE_BILLER"), eq("BILLER"), eq(1L), anyMap(), anyMap(), eq("API upgrade")
        );
    }

    @Test
    void disableBiller_CascadesToActiveServicesAndAudits() {
        Biller biller = activeBiller(1L, "AQUACO", "AquaCo", "Water");
        BillerService activeSvc = new BillerService();
        activeSvc.setId(10L);
        activeSvc.setBiller(biller);
        activeSvc.setName("Water Bill");
        activeSvc.setStatus(BillerStatus.ACTIVE);

        when(billerRepository.findById(1L)).thenReturn(Optional.of(biller));
        when(billerRepository.save(any(Biller.class))).thenAnswer(inv -> inv.getArgument(0));
        when(billerServiceRepository.findAllByBillerIdAndStatusOrderByIdAsc(1L, BillerStatus.ACTIVE))
                .thenReturn(List.of(activeSvc));

        BillerDetailResponse result = catalogService.disableBiller(1L, "Scheduled maintenance");

        assertThat(result.status()).isEqualTo("DISABLED");
        assertThat(activeSvc.getStatus()).isEqualTo(BillerStatus.DISABLED);
        verify(billerServiceRepository).saveAll(List.of(activeSvc));
        verify(auditService).record(
                any(), eq("DISABLE_BILLER"), eq("BILLER"), eq(1L), anyMap(), anyMap(), eq("Scheduled maintenance")
        );
    }

    @Test
    void disableBiller_AlreadyDisabled_ThrowsConflict() {
        Biller biller = activeBiller(1L, "AQUACO", "AquaCo", "Water");
        biller.setStatus(BillerStatus.DISABLED);
        when(billerRepository.findById(1L)).thenReturn(Optional.of(biller));

        assertThatThrownBy(() -> catalogService.disableBiller(1L, null))
                .isInstanceOf(CatalogConflictException.class);
    }

    // =========================================================================
    // Admin Service & InputField Management Tests (FR-6, FR-25)
    // =========================================================================

    @Test
    void addService_Success_SortsInputFieldsAndAudits() {
        Biller biller = activeBiller(1L, "TOPUPNET", "TopUpNet", "Mobile");
        InputFieldRequest amountField = new InputFieldRequest(
                "amount", "Top-up Amount", "DECIMAL", true, null, 2
        );
        InputFieldRequest phoneField = new InputFieldRequest(
                "phoneNumber", "Mobile Number", "STRING", true, "^01[0125][0-9]{8}$", 1
        );
        CreateServiceRequest request = new CreateServiceRequest(
                "Mobile Recharge", new BigDecimal("5.00"), new BigDecimal("10000.00"),
                List.of(amountField, phoneField), "Add mobile recharge"
        );

        when(billerRepository.findById(1L)).thenReturn(Optional.of(biller));
        when(billerServiceRepository.existsByBillerIdAndNameIgnoreCase(1L, "Mobile Recharge")).thenReturn(false);
        when(billerServiceRepository.save(any(BillerService.class))).thenAnswer(inv -> {
            BillerService s = inv.getArgument(0);
            s.setId(20L);
            return s;
        });

        ServiceResponse response = catalogService.addService(1L, request);

        assertThat(response.id()).isEqualTo(20L);
        assertThat(response.inputFields()).extracting("fieldName")
                .containsExactly("phoneNumber", "amount");
        verify(auditService).record(
                any(), eq("CREATE_SERVICE"), eq("SERVICE"), eq(20L), isNull(), anyMap(), eq("Add mobile recharge")
        );
    }

    @Test
    void addService_MinGreaterThanMax_ThrowsValidation() {
        Biller biller = activeBiller(1L, "ELECTROCO", "ElectroCo", "Electricity");
        when(billerRepository.findById(1L)).thenReturn(Optional.of(biller));
        when(billerServiceRepository.existsByBillerIdAndNameIgnoreCase(1L, "Bill")).thenReturn(false);

        CreateServiceRequest badRequest = new CreateServiceRequest(
                "Bill", new BigDecimal("500.00"), new BigDecimal("100.00"), List.of(), null
        );

        assertThatThrownBy(() -> catalogService.addService(1L, badRequest))
                .isInstanceOf(CatalogValidationException.class)
                .satisfies(ex -> assertThat(((CatalogValidationException) ex).getFieldErrors()).containsKey("minAmount"));

        verify(billerServiceRepository, never()).save(any());
    }

    @Test
    void addService_DisabledBiller_ThrowsValidation() {
        Biller disabled = activeBiller(1L, "AQUACO", "AquaCo", "Water");
        disabled.setStatus(BillerStatus.DISABLED);
        when(billerRepository.findById(1L)).thenReturn(Optional.of(disabled));

        CreateServiceRequest request = new CreateServiceRequest(
                "Water Bill", new BigDecimal("5.00"), new BigDecimal("5000.00"), List.of(), null
        );

        assertThatThrownBy(() -> catalogService.addService(1L, request))
                .isInstanceOf(CatalogValidationException.class)
                .satisfies(ex -> assertThat(((CatalogValidationException) ex).getFieldErrors()).containsKey("billerId"));
    }

    @Test
    void addService_InvalidRegexPattern_ThrowsValidation() {
        Biller biller = activeBiller(1L, "ELECTROCO", "ElectroCo", "Electricity");
        when(billerRepository.findById(1L)).thenReturn(Optional.of(biller));
        when(billerServiceRepository.existsByBillerIdAndNameIgnoreCase(1L, "Bill")).thenReturn(false);

        InputFieldRequest badField = new InputFieldRequest(
                "meter", "Meter", "STRING", true, "[unclosed-regex", 1
        );
        CreateServiceRequest request = new CreateServiceRequest(
                "Bill", new BigDecimal("5.00"), new BigDecimal("5000.00"), List.of(badField), null
        );

        assertThatThrownBy(() -> catalogService.addService(1L, request))
                .isInstanceOf(CatalogValidationException.class)
                .satisfies(ex -> assertThat(((CatalogValidationException) ex).getFieldErrors())
                        .containsKey("inputFields.meter.validationRule"));
    }

    @Test
    void disableService_Success_UpdatesStatusAndAudits() {
        BillerService service = new BillerService();
        service.setId(30L);
        service.setName("Internet Bill");
        service.setStatus(BillerStatus.ACTIVE);

        when(billerServiceRepository.findById(30L)).thenReturn(Optional.of(service));
        when(billerServiceRepository.save(any(BillerService.class))).thenAnswer(inv -> inv.getArgument(0));

        ServiceResponse response = catalogService.disableService(30L, "Deprecated plan");

        assertThat(response.status()).isEqualTo("DISABLED");
        verify(auditService).record(
                any(), eq("DISABLE_SERVICE"), eq("SERVICE"), eq(30L), anyMap(), anyMap(), eq("Deprecated plan")
        );
    }

    // =========================================================================
    // Customer Read & Internal Module Validation Tests (FR-7)
    // =========================================================================

    @Test
    void listActiveBillers_NoCategory_GroupsByCategory() {
        Biller b1 = activeBiller(1L, "ELECTROCO", "ElectroCo", "Electricity");
        Biller b2 = activeBiller(2L, "TOPUPNET", "TopUpNet", "Mobile");
        when(billerRepository.findAllByStatusOrderByCategoryAscNameAsc(BillerStatus.ACTIVE))
                .thenReturn(List.of(b1, b2));

        CategorizedBillersResponse response = catalogService.listActiveBillers(null);

        assertThat(response.totalCount()).isEqualTo(2);
        assertThat(response.billersByCategory()).containsKeys("Electricity", "Mobile");
    }

    @Test
    void listActiveBillers_WithCategoryFilter_QueriesFilteredRepository() {
        Biller b1 = activeBiller(1L, "ELECTROCO", "ElectroCo", "Electricity");
        when(billerRepository.findAllByStatusAndCategoryIgnoreCaseOrderByNameAsc(BillerStatus.ACTIVE, "Electricity"))
                .thenReturn(List.of(b1));

        CategorizedBillersResponse response = catalogService.listActiveBillers("  Electricity ");

        assertThat(response.totalCount()).isEqualTo(1);
        assertThat(response.billers()).hasSize(1);
    }

    @Test
    void getActiveBillerDetails_DisabledOrMissing_ThrowsNotFound() {
        when(billerRepository.findByIdAndStatus(99L, BillerStatus.ACTIVE)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> catalogService.getActiveBillerDetails(99L))
                .isInstanceOf(CatalogNotFoundException.class);
    }

    @Test
    void getActiveService_WhenParentBillerDisabled_ThrowsNotFound() {
        Biller disabledBiller = activeBiller(1L, "AQUACO", "AquaCo", "Water");
        disabledBiller.setStatus(BillerStatus.DISABLED);

        BillerService service = new BillerService();
        service.setId(5L);
        service.setBiller(disabledBiller);
        service.setStatus(BillerStatus.ACTIVE);

        when(billerServiceRepository.findByIdAndStatus(5L, BillerStatus.ACTIVE))
                .thenReturn(Optional.of(service));

        assertThatThrownBy(() -> catalogService.getActiveService(5L))
                .isInstanceOf(CatalogNotFoundException.class);
    }

    @Test
    void validateInputValues_EnforcesRequiredDataTypesAndRegex() {
        InputField meterField = new InputField();
        meterField.setFieldName("meterNumber");
        meterField.setDisplayName("Meter Number");
        meterField.setDataType("STRING");
        meterField.setRequired(true);
        meterField.setValidationRule("^[0-9]{10}$");
        meterField.setDisplayOrder(1);

        InputField unitsField = new InputField();
        unitsField.setFieldName("units");
        unitsField.setDisplayName("Units");
        unitsField.setDataType("INTEGER");
        unitsField.setRequired(false);
        unitsField.setDisplayOrder(2);

        BillerService service = new BillerService();
        service.setInputFields(List.of(meterField, unitsField));

        // Valid input passes
        assertThatCode(() -> catalogService.validateInputValues(
                service, Map.of("meterNumber", "1234567890", "units", "25")
        )).doesNotThrowAnyException();

        // Missing required field fails
        assertThatThrownBy(() -> catalogService.validateInputValues(service, Map.of()))
                .isInstanceOf(CatalogValidationException.class)
                .satisfies(ex -> assertThat(((CatalogValidationException) ex).getFieldErrors())
                        .containsKey("meterNumber"));

        // Invalid INTEGER type fails
        assertThatThrownBy(() -> catalogService.validateInputValues(
                service, Map.of("meterNumber", "1234567890", "units", "not-a-number")
        ))
                .isInstanceOf(CatalogValidationException.class)
                .satisfies(ex -> assertThat(((CatalogValidationException) ex).getFieldErrors())
                        .containsKey("units"));

        // Regex mismatch fails
        assertThatThrownBy(() -> catalogService.validateInputValues(
                service, Map.of("meterNumber", "ABC")
        ))
                .isInstanceOf(CatalogValidationException.class)
                .satisfies(ex -> assertThat(((CatalogValidationException) ex).getFieldErrors())
                        .containsKey("meterNumber"));
    }

    @Test
    void getActiveBillerDetails_WhenActive_ReturnsActiveServicesAndOrderedInputFields() {
        Biller biller = activeBiller(1L, "ELECTROCO", "ElectroCo", "Electricity");

        InputField secondField = InputField.builder()
                .id(20L).fieldName("notes").displayName("Notes").dataType("STRING")
                .required(false).displayOrder(2).build();
        InputField firstField = InputField.builder()
                .id(10L).fieldName("meterNumber").displayName("Meter Number").dataType("STRING")
                .required(true).validationRule("^[0-9]{10}$").displayOrder(1).build();

        BillerService activeSvc = BillerService.builder()
                .id(11L).biller(biller).name("Electricity Bill")
                .minAmount(new BigDecimal("5.00")).maxAmount(new BigDecimal("10000.00"))
                .status(BillerStatus.ACTIVE).inputFields(List.of(secondField, firstField)).build();

        when(billerRepository.findByIdAndStatus(1L, BillerStatus.ACTIVE)).thenReturn(Optional.of(biller));
        when(billerServiceRepository.findAllByBillerIdAndStatusOrderByIdAsc(1L, BillerStatus.ACTIVE))
                .thenReturn(List.of(activeSvc));

        BillerDetailResponse details = catalogService.getActiveBillerDetails(1L);

        assertThat(details.id()).isEqualTo(1L);
        assertThat(details.code()).isEqualTo("ELECTROCO");
        assertThat(details.services()).hasSize(1);
        assertThat(details.services().get(0).inputFields())
                .extracting(InputFieldResponse::fieldName)
                .containsExactly("meterNumber", "notes");
        assertThat(biller.isActive()).isTrue();
        assertThat(activeSvc.isActive()).isTrue();
    }

    @Test
    void createBiller_DuplicateServiceNameInSameRequest_ThrowsValidationAndDoesNotAudit() {
        CreateServiceRequest svc1 = new CreateServiceRequest(
                "Water Bill", new BigDecimal("5.00"), new BigDecimal("500.00"), List.of(), null
        );
        CreateServiceRequest svc2 = new CreateServiceRequest(
                "water bill", new BigDecimal("10.00"), new BigDecimal("1000.00"), List.of(), null
        );
        CreateBillerRequest request = new CreateBillerRequest(
                "AQUACO", "AquaCo", "Water", "SYNC", 10, List.of(svc1, svc2), null
        );

        when(billerRepository.existsByCodeIgnoreCase("AQUACO")).thenReturn(false);
        when(billerRepository.existsByNameIgnoreCase("AquaCo")).thenReturn(false);
        when(billerRepository.save(any(Biller.class))).thenAnswer(inv -> {
            Biller b = inv.getArgument(0);
            b.setId(2L);
            return b;
        });
        when(billerServiceRepository.save(any(BillerService.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThatThrownBy(() -> catalogService.createBiller(request))
                .isInstanceOf(CatalogValidationException.class)
                .satisfies(ex -> assertThat(((CatalogValidationException) ex).getFieldErrors()).containsKey("services"));

        verify(auditService, never()).record(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void updateBiller_DuplicateCodeOrNameOrMissingId_ThrowsExpectedExceptions() {
        when(billerRepository.findById(404L)).thenReturn(Optional.empty());
        UpdateBillerRequest updateReq = new UpdateBillerRequest(
                "AQUACO", "AquaCo", "Water", "SYNC", 10, "Rename"
        );
        assertThatThrownBy(() -> catalogService.updateBiller(404L, updateReq))
                .isInstanceOf(CatalogNotFoundException.class);

        Biller existing = activeBiller(1L, "ELECTROCO", "ElectroCo", "Electricity");
        when(billerRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(billerRepository.existsByCodeIgnoreCaseAndIdNot("AQUACO", 1L)).thenReturn(true);
        when(billerRepository.existsByNameIgnoreCaseAndIdNot("AquaCo", 1L)).thenReturn(true);

        assertThatThrownBy(() -> catalogService.updateBiller(1L, updateReq))
                .isInstanceOf(CatalogValidationException.class)
                .satisfies(ex -> assertThat(((CatalogValidationException) ex).getFieldErrors())
                        .containsKeys("code", "name"));

        verify(billerRepository, never()).save(any());
        verify(auditService, never()).record(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void addService_DuplicateServiceNameZeroOrNegativeBoundsAndInvalidInputFields_ThrowsValidation() {
        Biller biller = activeBiller(1L, "ELECTROCO", "ElectroCo", "Electricity");
        when(billerRepository.findById(1L)).thenReturn(Optional.of(biller));

        // Duplicate service name under same biller
        when(billerServiceRepository.existsByBillerIdAndNameIgnoreCase(1L, "Electricity Bill")).thenReturn(true);
        CreateServiceRequest duplicateSvc = new CreateServiceRequest(
                "Electricity Bill", new BigDecimal("5.00"), new BigDecimal("100.00"), List.of(), null
        );
        assertThatThrownBy(() -> catalogService.addService(1L, duplicateSvc))
                .isInstanceOf(CatalogValidationException.class)
                .satisfies(ex -> assertThat(((CatalogValidationException) ex).getFieldErrors()).containsKey("name"));

        // Zero/negative bounds
        when(billerServiceRepository.existsByBillerIdAndNameIgnoreCase(1L, "Bad Bounds")).thenReturn(false);
        CreateServiceRequest zeroBounds = new CreateServiceRequest(
                "Bad Bounds", BigDecimal.ZERO, new BigDecimal("-10.00"), List.of(), null
        );
        assertThatThrownBy(() -> catalogService.addService(1L, zeroBounds))
                .isInstanceOf(CatalogValidationException.class)
                .satisfies(ex -> assertThat(((CatalogValidationException) ex).getFieldErrors())
                        .containsKeys("minAmount", "maxAmount"));

        // Duplicate input field name + unsupported data type
        when(billerServiceRepository.existsByBillerIdAndNameIgnoreCase(1L, "Bad Fields")).thenReturn(false);
        InputFieldRequest f1 = new InputFieldRequest("meter", "Meter", "STRING", true, null, 1);
        InputFieldRequest f2 = new InputFieldRequest("METER", "Meter Dup", "DATE", false, null, 2);
        CreateServiceRequest badFields = new CreateServiceRequest(
                "Bad Fields", new BigDecimal("5.00"), new BigDecimal("500.00"), List.of(f1, f2), null
        );
        assertThatThrownBy(() -> catalogService.addService(1L, badFields))
                .isInstanceOf(CatalogValidationException.class)
                .satisfies(ex -> assertThat(((CatalogValidationException) ex).getFieldErrors())
                        .containsKeys("inputFields.METER", "inputFields.METER.dataType"));

        verify(billerServiceRepository, never()).save(any());
    }

    @Test
    void disableService_AlreadyDisabledOrMissing_ThrowsConflictOrNotFound() {
        when(billerServiceRepository.findById(404L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> catalogService.disableService(404L, null))
                .isInstanceOf(CatalogNotFoundException.class);

        BillerService disabled = BillerService.builder()
                .id(30L).name("Old Plan").status(BillerStatus.DISABLED).build();
        when(billerServiceRepository.findById(30L)).thenReturn(Optional.of(disabled));

        assertThat(disabled.isActive()).isFalse();
        assertThatThrownBy(() -> catalogService.disableService(30L, "Duplicate disable"))
                .isInstanceOf(CatalogConflictException.class);
        verify(auditService, never()).record(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void internalReadHelpers_HandleActiveDisabledNullAndMissingEntities() {
        Biller biller = activeBiller(1L, "ELECTROCO", "ElectroCo", "Electricity");
        BillerService activeSvc = BillerService.builder()
                .id(10L).biller(biller).name("Electricity Bill").status(BillerStatus.ACTIVE).build();

        when(billerRepository.findByIdAndStatus(1L, BillerStatus.ACTIVE)).thenReturn(Optional.of(biller));
        when(billerServiceRepository.findByIdAndStatus(10L, BillerStatus.ACTIVE)).thenReturn(Optional.of(activeSvc));
        when(billerRepository.findById(1L)).thenReturn(Optional.of(biller));
        when(billerServiceRepository.findById(10L)).thenReturn(Optional.of(activeSvc));

        assertThat(catalogService.getActiveBiller(1L)).isSameAs(biller);
        assertThat(catalogService.getActiveService(10L)).isSameAs(activeSvc);
        assertThat(catalogService.findBillerById(null)).isEmpty();
        assertThat(catalogService.findBillerById(1L)).contains(biller);
        assertThat(catalogService.findServiceById(null)).isEmpty();
        assertThat(catalogService.findServiceById(10L)).contains(activeSvc);

        // Disabled service rejected by getActiveService
        when(billerServiceRepository.findByIdAndStatus(11L, BillerStatus.ACTIVE)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> catalogService.getActiveService(11L))
                .isInstanceOf(CatalogNotFoundException.class);

        // Disabled biller rejected by isActive()
        biller.setStatus(BillerStatus.DISABLED);
        assertThat(biller.isActive()).isFalse();
    }

    @Test
    void validateInputValues_CoversDecimalBooleanNullAndUnsupportedDataTypes() {
        InputField amountField = InputField.builder()
                .fieldName("amount").displayName("Amount").dataType("DECIMAL")
                .required(true).displayOrder(1).build();
        InputField autoRenewField = InputField.builder()
                .fieldName("autoRenew").displayName("Auto Renew").dataType("BOOLEAN")
                .required(false).displayOrder(2).build();
        InputField unconstrainedField = InputField.builder()
                .fieldName("note").displayName("Note").dataType(null)
                .required(false).displayOrder(3).build();

        BillerService service = BillerService.builder()
                .inputFields(List.of(amountField, autoRenewField, unconstrainedField)).build();

        // Valid DECIMAL + BOOLEAN + null dataType passes
        assertThatCode(() -> catalogService.validateInputValues(
                service, Map.of("amount", "125.50", "autoRenew", "true", "note", "anything")
        )).doesNotThrowAnyException();

        assertThatCode(() -> catalogService.validateInputValues(
                service, Map.of("amount", "50", "autoRenew", "FALSE")
        )).doesNotThrowAnyException();

        // Invalid DECIMAL and BOOLEAN fail with exact field keys
        assertThatThrownBy(() -> catalogService.validateInputValues(
                service, Map.of("amount", "not-decimal", "autoRenew", "yes")
        ))
                .isInstanceOf(CatalogValidationException.class)
                .satisfies(ex -> assertThat(((CatalogValidationException) ex).getFieldErrors())
                        .containsKeys("amount", "autoRenew"));

        // Unsupported dataType fails cleanly
        InputField unsupportedField = InputField.builder()
                .fieldName("custom").displayName("Custom").dataType("XML")
                .required(true).displayOrder(1).build();
        BillerService unsupportedSvc = BillerService.builder().inputFields(List.of(unsupportedField)).build();
        assertThatThrownBy(() -> catalogService.validateInputValues(unsupportedSvc, Map.of("custom", "val")))
                .isInstanceOf(CatalogValidationException.class)
                .satisfies(ex -> assertThat(((CatalogValidationException) ex).getFieldErrors()).containsKey("custom"));

        // Null inputFields list & null inputValues map handled safely
        BillerService emptySvc = BillerService.builder().inputFields(null).build();
        assertThatCode(() -> catalogService.validateInputValues(emptySvc, null)).doesNotThrowAnyException();
    }

    @Test
    void adminMutations_WithAuthenticatedCustomUserDetails_RecordTrueAdminUserIdInAuditLog() {
        AdminAccount admin = AdminAccount.builder()
                .id(77L)
                .role(Role.ADMIN)
                .fullName("Catalog Admin")
                .phoneNumber("01012345678")
                .email("admin@paylink.eg")
                .passwordHash("hash")
                .build();
        CustomUserDetails adminDetails = new CustomUserDetails(admin);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(adminDetails, null, adminDetails.getAuthorities())
        );

        // 1. Create Biller
        CreateBillerRequest createReq = new CreateBillerRequest(
                "GASCO", "GasCo", "Gas", "SYNC", 10, null, null
        );
        when(billerRepository.existsByCodeIgnoreCase("GASCO")).thenReturn(false);
        when(billerRepository.existsByNameIgnoreCase("GasCo")).thenReturn(false);
        when(billerRepository.save(any(Biller.class))).thenAnswer(inv -> {
            Biller b = inv.getArgument(0);
            if (b.getId() == null) {
                b.setId(5L);
            }
            return b;
        });

        catalogService.createBiller(createReq);
        verify(auditService).record(
                eq(77L), eq("CREATE_BILLER"), eq("BILLER"), eq(5L), isNull(), anyMap(), eq("Created biller GASCO")
        );

        // 2. Update Biller
        Biller persisted = activeBiller(5L, "GASCO", "GasCo", "Gas");
        when(billerRepository.findById(5L)).thenReturn(Optional.of(persisted));
        when(billerRepository.existsByCodeIgnoreCaseAndIdNot("GASCO", 5L)).thenReturn(false);
        when(billerRepository.existsByNameIgnoreCaseAndIdNot("GasCo Egypt", 5L)).thenReturn(false);
        when(billerServiceRepository.findAllByBillerIdAndStatusOrderByIdAsc(5L, BillerStatus.ACTIVE))
                .thenReturn(List.of());

        catalogService.updateBiller(5L, new UpdateBillerRequest(
                "GASCO", "GasCo Egypt", "Gas", "SYNC", 12, "Official rename"
        ));
        verify(auditService).record(
                eq(77L), eq("UPDATE_BILLER"), eq("BILLER"), eq(5L), anyMap(), anyMap(), eq("Official rename")
        );

        // 3. Add Service
        when(billerServiceRepository.existsByBillerIdAndNameIgnoreCase(5L, "Gas Bill")).thenReturn(false);
        when(billerServiceRepository.save(any(BillerService.class))).thenAnswer(inv -> {
            BillerService s = inv.getArgument(0);
            if (s.getId() == null) {
                s.setId(50L);
            }
            return s;
        });
        catalogService.addService(5L, new CreateServiceRequest(
                "Gas Bill", new BigDecimal("5.00"), new BigDecimal("5000.00"), null, null
        ));
        verify(auditService).record(
                eq(77L), eq("CREATE_SERVICE"), eq("SERVICE"), eq(50L), isNull(), anyMap(),
                eq("Added service 'Gas Bill' to biller GASCO")
        );

        // 4. Disable Service
        BillerService activeSvc = BillerService.builder()
                .id(50L).biller(persisted).name("Gas Bill").status(BillerStatus.ACTIVE).build();
        when(billerServiceRepository.findById(50L)).thenReturn(Optional.of(activeSvc));
        catalogService.disableService(50L, null);
        verify(auditService).record(
                eq(77L), eq("DISABLE_SERVICE"), eq("SERVICE"), eq(50L), anyMap(), anyMap(),
                eq("Disabled service 'Gas Bill'")
        );

        // 5. Disable Biller
        catalogService.disableBiller(5L, null);
        verify(auditService).record(
                eq(77L), eq("DISABLE_BILLER"), eq("BILLER"), eq(5L), anyMap(), anyMap(), eq("Disabled biller GASCO")
        );
    }

    private Biller activeBiller(Long id, String code, String name, String category) {
        Biller biller = new Biller();
        biller.setId(id);
        biller.setCode(code);
        biller.setName(name);
        biller.setCategory(category);
        biller.setIntegrationType(ProcessingMode.SYNC);
        biller.setTimeoutSeconds(10);
        biller.setStatus(BillerStatus.ACTIVE);
        return biller;
    }
}