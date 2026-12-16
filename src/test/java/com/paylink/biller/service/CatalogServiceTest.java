package com.paylink.biller.service;

import com.paylink.biller.dto.CatalogRequests;
import com.paylink.biller.model.Biller;
import com.paylink.biller.model.BillerService;
import com.paylink.biller.model.BillerStatus;
import com.paylink.biller.model.InputField;
import com.paylink.biller.model.ProcessingMode;
import com.paylink.biller.repository.BillerRepository;
import com.paylink.biller.repository.BillerServiceRepository;
import com.paylink.common.service.AuditService;
import com.paylink.fee.model.FeeRule;
import com.paylink.fee.model.FeeType;
import com.paylink.biller.repository.FeeRuleRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.math.BigDecimal;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class CatalogServiceTest {

    @Mock
    private BillerRepository billerRepository;
    @Mock
    private BillerServiceRepository billerServiceRepository;
    @Mock
    private FeeRuleRepository feeRuleRepository;
    @Mock
    private AuditService auditService;

    @InjectMocks
    private CatalogService catalogService;

    private Biller biller;
    private BillerService service;

    @BeforeEach
    void setUp() {
        InputField subscriberNumber = InputField.builder()
                .fieldName("subscriberNumber")
                .displayName("Subscriber Number")
                .dataType("INTEGER")
                .required(true)
                .validationRule("[0-9]{6}")
                .displayOrder(1)
                .build();
        service = BillerService.builder()
                .id(10L)
                .name("Water Bill")
                .status(BillerStatus.ACTIVE)
                .inputFields(List.of(subscriberNumber))
                .build();
        biller = Biller.builder()
                .id(1L)
                .status(BillerStatus.ACTIVE)
                .services(List.of(service))
                .build();

    }

    @Test
    void validatesRequiredValuesAndConfiguredFormat() {
        when(billerRepository.findById(1L)).thenReturn(Optional.of(biller));
        when(billerServiceRepository.findByIdAndBillerId(10L, 1L))
                .thenReturn(Optional.of(service));
        var result = catalogService.validateInputValues(
                1L, 10L, Map.of("subscriberNumber", "123456"));

        assertTrue(result.valid());
        assertTrue(result.errors().isEmpty());
    }

    @Test
    void reportsMissingMalformedAndUnknownInputValues() {
        when(billerRepository.findById(1L)).thenReturn(Optional.of(biller));
        when(billerServiceRepository.findByIdAndBillerId(10L, 1L))
                .thenReturn(Optional.of(service));
        var missing = catalogService.validateInputValues(1L, 10L, Map.of());
        var malformed = catalogService.validateInputValues(
                1L, 10L, Map.of("subscriberNumber", "123", "other", "value"));

        assertFalse(missing.valid());
        assertEquals("This field is required", missing.errors().get("subscriberNumber"));
        assertFalse(malformed.valid());
        assertTrue(malformed.errors().containsKey("subscriberNumber"));
        assertEquals("Unknown input field", malformed.errors().get("other"));
    }

    @Test
    void doesNotValidateInputsForDisabledBillers() {
        when(billerRepository.findById(1L)).thenReturn(Optional.of(biller));
        biller.setStatus(BillerStatus.DISABLED);

        ResponseStatusException exception = assertThrows(ResponseStatusException.class,
                () -> catalogService.validateInputValues(
                        1L, 10L, Map.of("subscriberNumber", "123456")));

        assertEquals(404, exception.getStatusCode().value());
    }

    @Test
    void createsActiveBillerWithServiceAndInputRules() {
        CatalogRequests.CreateBillerRequest request = createRequest();
        when(billerRepository.findByCodeIgnoreCase("AQUACO")).thenReturn(Optional.empty());
        when(billerRepository.findByNameIgnoreCase("AquaCo")).thenReturn(Optional.empty());
        when(billerRepository.saveAndFlush(any(Biller.class))).thenAnswer(invocation -> {
            Biller saved = invocation.getArgument(0);
            saved.setId(2L);
            saved.getServices().getFirst().setId(20L);
            return saved;
        });
        when(feeRuleRepository.findByServiceIdAndStatusOrderByEffectiveFromDesc(
                20L, BillerStatus.ACTIVE)).thenReturn(List.of(FeeRule.builder()
                .serviceId(20L)
                .feeType(FeeType.FIXED)
                .fixedAmount(new BigDecimal("2.50"))
                .effectiveFrom(Instant.now())
                .status(BillerStatus.ACTIVE)
                .build()));

        var result = catalogService.createBiller(7L, request);

        assertEquals(BillerStatus.ACTIVE, result.status());
        assertEquals("Water", result.category());
        assertEquals(1, result.services().size());
        assertEquals("subscriberNumber", result.services().getFirst().inputFields().getFirst().fieldName());
        assertEquals(new BigDecimal("2.50"),
                result.services().getFirst().feeRules().getFirst().fixedAmount());
        verify(auditService).record(any(), any(), any(), any(), any(), any(), any());
    }

    private CatalogRequests.CreateBillerRequest createRequest() {
        CatalogRequests.InputFieldRequest inputField = new CatalogRequests.InputFieldRequest(
                "subscriberNumber", "Subscriber Number", "INTEGER", true,
                "[0-9]{6}", 1);
        CatalogRequests.FeeRuleRequest feeRule = new CatalogRequests.FeeRuleRequest(
                FeeType.FIXED, new BigDecimal("2.50"), null, null, null, null, null, null);
        CatalogRequests.ServiceRequest waterBill = new CatalogRequests.ServiceRequest(
                "Water Bill", new BigDecimal("5.00"), new BigDecimal("10000.00"),
                List.of(inputField), feeRule);
        return new CatalogRequests.CreateBillerRequest(
                "AQUACO", "AquaCo", "Water", ProcessingMode.SYNC, 10, List.of(waterBill));
    }
}
