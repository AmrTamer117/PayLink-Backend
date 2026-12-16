package com.paylink.biller.service;

import com.paylink.biller.dto.CatalogRequests;
import com.paylink.biller.dto.CatalogResponses;
import com.paylink.biller.model.Biller;
import com.paylink.biller.model.BillerService;
import com.paylink.biller.model.BillerStatus;
import com.paylink.biller.model.InputField;
import com.paylink.biller.repository.BillerRepository;
import com.paylink.biller.repository.BillerServiceRepository;
import com.paylink.common.service.AuditService;
import com.paylink.fee.model.FeeRule;
import com.paylink.biller.repository.FeeRuleRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class CatalogService {

    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");
    private static final Pattern PHONE_PATTERN = Pattern.compile("^\\+?[0-9]{7,15}$");
    private static final Set<String> SUPPORTED_FIELD_TYPES =
            Set.of("STRING", "INTEGER", "NUMBER", "DECIMAL", "EMAIL", "PHONE");

    private final BillerRepository billerRepository;
    private final BillerServiceRepository billerServiceRepository;
    private final FeeRuleRepository feeRuleRepository;
    private final AuditService auditService;

    @Transactional(readOnly = true)
    public List<CatalogResponses.BillerView> getActiveCatalog() {
        return billerRepository.findByStatusOrderByCategoryAscNameAsc(BillerStatus.ACTIVE)
                .stream()
                .map(biller -> toView(biller, true))
                .toList();
    }

    @Transactional(readOnly = true)
    public CatalogResponses.BillerView getActiveBiller(Long billerId) {
        Biller biller = findBiller(billerId);
        if (!biller.isActive()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Active biller not found");
        }
        return toView(biller, true);
    }

    @Transactional
    public CatalogResponses.BillerView createBiller(
            Long actorId, CatalogRequests.CreateBillerRequest request) {
        validateBillerUnique(request.code(), request.name(), null);
        validateServices(request.services());

        Biller biller = Biller.builder()
                .code(request.code().trim())
                .name(request.name().trim())
                .category(request.category().trim())
                .integrationType(request.integrationType())
                .timeoutSeconds(request.timeoutSeconds())
                .status(BillerStatus.ACTIVE)
                .services(new ArrayList<>())
                .build();

        for (CatalogRequests.ServiceRequest serviceRequest : request.services()) {
            biller.getServices().add(createService(biller, serviceRequest));
        }

        Biller saved = billerRepository.saveAndFlush(biller);
        for (int i = 0; i < saved.getServices().size(); i++) {
            BillerService service = saved.getServices().get(i);
            feeRuleRepository.save(toFeeRule(service.getId(), request.services().get(i).feeRule()));
        }
        Map<String, Object> auditValue = billerAuditValue(saved);
        List<Map<String, Object>> servicesAuditValue = new ArrayList<>();
        for (int i = 0; i < saved.getServices().size(); i++) {
            servicesAuditValue.add(serviceAuditValue(
                    saved.getServices().get(i), request.services().get(i).feeRule()));
        }
        auditValue.put("services", servicesAuditValue);
        auditService.record(actorId, "CREATE_BILLER", "BILLER", saved.getId(),
                null, auditValue, "Biller and catalog services created");
        return toView(saved, false);
    }

    @Transactional
    public CatalogResponses.BillerView updateBiller(
            Long actorId, Long billerId, CatalogRequests.UpdateBillerRequest request) {
        Biller biller = findBiller(billerId);
        validateBillerUnique(request.code(), request.name(), billerId);
        Map<String, Object> oldValue = billerAuditValue(biller);
        biller.setCode(request.code().trim());
        biller.setName(request.name().trim());
        biller.setCategory(request.category().trim());
        biller.setIntegrationType(request.integrationType());
        biller.setTimeoutSeconds(request.timeoutSeconds());
        Biller saved = billerRepository.save(biller);
        auditService.record(actorId, "UPDATE_BILLER", "BILLER", billerId,
                oldValue, billerAuditValue(saved), "Biller catalog details updated");
        return toView(saved, false);
    }

    @Transactional
    public CatalogResponses.BillerView setBillerStatus(
            Long actorId, Long billerId, BillerStatus status, String reason) {
        requireReason(reason);
        Biller biller = findBiller(billerId);
        BillerStatus previous = biller.getStatus();
        if (previous == status) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Biller already has the requested status");
        }
        biller.setStatus(status);
        Biller saved = billerRepository.save(biller);
        auditService.record(actorId, "CHANGE_BILLER_STATUS", "BILLER", billerId,
                Map.of("status", previous.name()),
                Map.of("status", saved.getStatus().name()), reason);
        return toView(saved, false);
    }

    @Transactional
    public CatalogResponses.ServiceView addService(
            Long actorId, Long billerId, CatalogRequests.ServiceRequest request) {
        Biller biller = findBiller(billerId);
        validateServices(List.of(request));
        if (biller.getServices().stream()
                .filter(BillerService::isActive)
                .anyMatch(existing -> existing.getName().equalsIgnoreCase(request.name().trim()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A service with this name already exists for the biller");
        }

        BillerService service = billerServiceRepository.saveAndFlush(createService(biller, request));
        feeRuleRepository.save(toFeeRule(service.getId(), request.feeRule()));
        auditService.record(actorId, "CREATE_BILLER_SERVICE", "BILLER_SERVICE", service.getId(),
                null, serviceAuditValue(service, request.feeRule()),
                "Biller service added");
        return toServiceView(service);
    }

    @Transactional
    public CatalogResponses.ServiceView updateService(
            Long actorId, Long billerId, Long serviceId, CatalogRequests.ServiceRequest request) {
        BillerService service = findService(billerId, serviceId);
        validateServices(List.of(request));
        boolean duplicateName = billerServiceRepository
                .findByBillerIdAndStatusOrderByNameAsc(billerId, BillerStatus.ACTIVE)
                .stream()
                .anyMatch(existing -> !existing.getId().equals(serviceId)
                        && existing.getName().equalsIgnoreCase(request.name().trim()));
        if (duplicateName) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A service with this name already exists for the biller");
        }

        List<FeeRule> previousFeeRules = feeRuleRepository
                .findByServiceIdAndStatusOrderByEffectiveFromDesc(serviceId, BillerStatus.ACTIVE);
        Map<String, Object> oldValue = serviceAuditValue(service, previousFeeRules);
        service.setName(request.name().trim());
        service.setMinAmount(request.minAmount());
        service.setMaxAmount(request.maxAmount());
        service.getInputFields().clear();
        request.inputFields().forEach(field -> service.getInputFields().add(toInputField(service, field)));
        BillerService saved = billerServiceRepository.saveAndFlush(service);

        List<FeeRule> activeRules = feeRuleRepository.findByServiceIdAndStatusOrderByEffectiveFromDesc(
                serviceId, BillerStatus.ACTIVE);
        Instant now = Instant.now();
        for (FeeRule activeRule : activeRules) {
            activeRule.setStatus(BillerStatus.DISABLED);
            Instant end = activeRule.getEffectiveFrom().isAfter(now)
                    ? activeRule.getEffectiveFrom() : now;
            activeRule.setEffectiveTo(end);
        }
        feeRuleRepository.saveAll(activeRules);
        feeRuleRepository.save(toFeeRule(serviceId, request.feeRule()));

        auditService.record(actorId, "UPDATE_BILLER_SERVICE", "BILLER_SERVICE", serviceId,
                oldValue, serviceAuditValue(saved, request.feeRule()),
                "Biller service details and fee rule updated");
        return toServiceView(saved);
    }

    @Transactional
    public CatalogResponses.ServiceView setServiceStatus(
            Long actorId, Long billerId, Long serviceId, BillerStatus status, String reason) {
        requireReason(reason);
        BillerService service = findService(billerId, serviceId);
        BillerStatus previous = service.getStatus();
        if (previous == status) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Service already has the requested status");
        }
        service.setStatus(status);
        BillerService saved = billerServiceRepository.save(service);
        auditService.record(actorId, "CHANGE_BILLER_SERVICE_STATUS", "BILLER_SERVICE", serviceId,
                Map.of("status", previous.name()),
                Map.of("status", saved.getStatus().name()), reason);
        return toServiceView(saved);
    }

    @Transactional(readOnly = true)
    public CatalogResponses.InputValidationResponse validateInputValues(
            Long billerId, Long serviceId, Map<String, String> values) {
        Biller biller = findBiller(billerId);
        if (!biller.isActive()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Active biller not found");
        }
        BillerService service = findService(billerId, serviceId);
        if (!service.isActive()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Active service not found");
        }

        Map<String, String> submitted = values == null ? Map.of() : values;
        Map<String, String> errors = new HashMap<>();
        Set<String> knownFields = service.getInputFields().stream()
                .map(InputField::getFieldName)
                .collect(Collectors.toSet());
        submitted.keySet().stream()
                .filter(key -> !knownFields.contains(key))
                .forEach(key -> errors.put(key, "Unknown input field"));

        for (InputField field : service.getInputFields()) {
            String value = submitted.get(field.getFieldName());
            if (value == null || value.isBlank()) {
                if (field.isRequired()) {
                    errors.put(field.getFieldName(), "This field is required");
                }
                continue;
            }
            String validationError = validateFieldValue(field, value);
            if (validationError != null) {
                errors.put(field.getFieldName(), validationError);
            }
        }
        return new CatalogResponses.InputValidationResponse(errors.isEmpty(), Map.copyOf(errors));
    }

    private BillerService createService(Biller biller, CatalogRequests.ServiceRequest request) {
        BillerService service = BillerService.builder()
                .biller(biller)
                .name(request.name().trim())
                .minAmount(request.minAmount())
                .maxAmount(request.maxAmount())
                .status(BillerStatus.ACTIVE)
                .inputFields(new ArrayList<>())
                .build();
        request.inputFields().forEach(field -> service.getInputFields().add(toInputField(service, field)));
        return service;
    }

    private InputField toInputField(
            BillerService service, CatalogRequests.InputFieldRequest request) {
        return InputField.builder()
                .service(service)
                .fieldName(request.fieldName().trim())
                .displayName(request.displayName().trim())
                .dataType(request.dataType().trim().toUpperCase(Locale.ROOT))
                .required(request.required())
                .validationRule(normalizePattern(request.validationRule()))
                .displayOrder(request.displayOrder())
                .build();
    }

    private FeeRule toFeeRule(Long serviceId, CatalogRequests.FeeRuleRequest request) {
        validateFeeRule(request);
        return FeeRule.builder()
                .serviceId(serviceId)
                .feeType(request.feeType())
                .fixedAmount(request.fixedAmount())
                .percentageRate(request.percentageRate())
                .minFee(request.minFee())
                .tierThreshold(request.tierThreshold())
                .feeAboveThreshold(request.feeAboveThreshold())
                .effectiveFrom(request.effectiveFrom() == null ? Instant.now() : request.effectiveFrom())
                .effectiveTo(request.effectiveTo())
                .status(BillerStatus.ACTIVE)
                .build();
    }

    private void validateServices(List<CatalogRequests.ServiceRequest> services) {
        Set<String> serviceNames = new HashSet<>();
        for (CatalogRequests.ServiceRequest service : services) {
            if (service.minAmount().compareTo(service.maxAmount()) > 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "minAmount must not exceed maxAmount");
            }
            if (!serviceNames.add(service.name().trim().toLowerCase(Locale.ROOT))) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Service names must be unique within a biller");
            }
            Set<String> fieldNames = new HashSet<>();
            for (CatalogRequests.InputFieldRequest field : service.inputFields()) {
                String fieldName = field.fieldName().trim().toLowerCase(Locale.ROOT);
                if (!fieldNames.add(fieldName)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "Input field names must be unique within a service");
                }
                if (!SUPPORTED_FIELD_TYPES.contains(field.dataType().trim().toUpperCase(Locale.ROOT))) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "Unsupported input field dataType: " + field.dataType());
                }
                normalizePattern(field.validationRule());
            }
            validateFeeRule(service.feeRule());
        }
    }

    private void validateFeeRule(CatalogRequests.FeeRuleRequest fee) {
        boolean valid = switch (fee.feeType()) {
            case FIXED -> fee.fixedAmount() != null;
            case PERCENTAGE -> fee.percentageRate() != null;
            case TIERED -> fee.tierThreshold() != null && fee.feeAboveThreshold() != null;
        };
        if (!valid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "The fee rule is missing a value required by its fee type");
        }

        if (fee.effectiveFrom() != null && fee.effectiveTo() != null
                && !fee.effectiveTo().isAfter(fee.effectiveFrom())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "effectiveTo must be later than effectiveFrom");
        }
    }

    private void requireReason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A reason is required");
        }
    }

    private String normalizePattern(String regex) {
        if (regex == null || regex.isBlank()) {
            return null;
        }
        try {
            Pattern.compile(regex);
            return regex;
        } catch (PatternSyntaxException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "validationRule must be a valid regular expression", exception);
        }
    }

    private String validateFieldValue(InputField field, String value) {
        String type = field.getDataType().toUpperCase(Locale.ROOT);
        boolean matchesType;
        try {
            matchesType = switch (type) {
                case "STRING" -> true;
                case "INTEGER" -> value.matches("-?\\d+");
                case "NUMBER", "DECIMAL" -> {
                    new BigDecimal(value);
                    yield true;
                }
                case "EMAIL" -> EMAIL_PATTERN.matcher(value).matches();
                case "PHONE" -> PHONE_PATTERN.matcher(value).matches();
                default -> false;
            };
        } catch (NumberFormatException exception) {
            matchesType = false;
        }
        if (!matchesType) {
            return "Value does not match the required " + type + " format";
        }
        String regex = field.getValidationRule();
        if (regex != null && !Pattern.matches(regex, value)) {
            return "Value does not match the required format";
        }
        return null;
    }

    private void validateBillerUnique(String code, String name, Long excludingId) {
        boolean codeExists = billerRepository.findByCodeIgnoreCase(code.trim())
                .filter(existing -> !existing.getId().equals(excludingId))
                .isPresent();
        boolean nameExists = billerRepository.findByNameIgnoreCase(name.trim())
                .filter(existing -> !existing.getId().equals(excludingId))
                .isPresent();
        if (codeExists || nameExists) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Biller code and name must be unique");
        }
    }

    private Biller findBiller(Long id) {
        return billerRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Biller not found"));
    }

    private BillerService findService(Long billerId, Long serviceId) {
        return billerServiceRepository.findByIdAndBillerId(serviceId, billerId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Service not found for this biller"));
    }

    private CatalogResponses.BillerView toView(Biller biller, boolean activeOnly) {
        List<CatalogResponses.ServiceView> services = biller.getServices().stream()
                .filter(service -> !activeOnly || service.isActive())
                .sorted(java.util.Comparator.comparing(BillerService::getName))
                .map(this::toServiceView)
                .toList();
        return new CatalogResponses.BillerView(biller.getId(), biller.getCode(), biller.getName(),
                biller.getCategory(), biller.getIntegrationType(), biller.getTimeoutSeconds(),
                biller.getStatus(), services);
    }

    private CatalogResponses.ServiceView toServiceView(BillerService service) {
        List<CatalogResponses.InputFieldView> fields = service.getInputFields().stream()
                .map(field -> new CatalogResponses.InputFieldView(field.getFieldName(),
                        field.getDisplayName(), field.getDataType(), field.isRequired(),
                        field.getValidationRule(), field.getDisplayOrder()))
                .toList();
        List<CatalogResponses.FeeRuleView> fees = feeRuleRepository
                .findByServiceIdAndStatusOrderByEffectiveFromDesc(
                        service.getId(), BillerStatus.ACTIVE)
                .stream()
                .filter(rule -> !rule.getEffectiveFrom().isAfter(Instant.now()))
                .filter(rule -> rule.getEffectiveTo() == null
                        || rule.getEffectiveTo().isAfter(Instant.now()))
                .map(rule -> new CatalogResponses.FeeRuleView(rule.getFeeType(),
                        rule.getFixedAmount(), rule.getPercentageRate(), rule.getMinFee(),
                        rule.getTierThreshold(), rule.getFeeAboveThreshold(),
                        rule.getEffectiveFrom(), rule.getEffectiveTo()))
                .toList();
        return new CatalogResponses.ServiceView(service.getId(), service.getName(),
                service.getMinAmount(), service.getMaxAmount(), service.getStatus(), fields, fees);
    }

    private Map<String, Object> billerAuditValue(Biller biller) {
        Map<String, Object> value = new HashMap<>();
        value.put("code", biller.getCode());
        value.put("name", biller.getName());
        value.put("category", biller.getCategory());
        value.put("integrationType", biller.getIntegrationType().name());
        value.put("timeoutSeconds", biller.getTimeoutSeconds());
        return value;
    }

    private Map<String, Object> serviceAuditValue(
            BillerService service, CatalogRequests.FeeRuleRequest feeRule) {
        Map<String, Object> value = serviceAuditValue(service);
        Map<String, Object> fee = new HashMap<>();
        fee.put("feeType", feeRule.feeType().name());
        fee.put("fixedAmount", feeRule.fixedAmount());
        fee.put("percentageRate", feeRule.percentageRate());
        fee.put("minFee", feeRule.minFee());
        fee.put("tierThreshold", feeRule.tierThreshold());
        fee.put("feeAboveThreshold", feeRule.feeAboveThreshold());
        fee.put("effectiveFrom", feeRule.effectiveFrom());
        fee.put("effectiveTo", feeRule.effectiveTo());
        value.put("feeRule", fee);
        return value;
    }

    private Map<String, Object> serviceAuditValue(
            BillerService service, List<FeeRule> feeRules) {
        Map<String, Object> value = serviceAuditValue(service);
        value.put("feeRules", feeRules.stream().map(rule -> {
            Map<String, Object> fee = new HashMap<>();
            fee.put("feeType", rule.getFeeType().name());
            fee.put("fixedAmount", rule.getFixedAmount());
            fee.put("percentageRate", rule.getPercentageRate());
            fee.put("minFee", rule.getMinFee());
            fee.put("tierThreshold", rule.getTierThreshold());
            fee.put("feeAboveThreshold", rule.getFeeAboveThreshold());
            fee.put("effectiveFrom", rule.getEffectiveFrom());
            fee.put("effectiveTo", rule.getEffectiveTo());
            return fee;
        }).toList());
        return value;
    }

    private Map<String, Object> serviceAuditValue(BillerService service) {
        Map<String, Object> value = new HashMap<>();
        value.put("name", service.getName());
        value.put("minAmount", service.getMinAmount());
        value.put("maxAmount", service.getMaxAmount());
        value.put("inputFields", service.getInputFields().stream().map(field -> {
            Map<String, Object> input = new HashMap<>();
            input.put("fieldName", field.getFieldName());
            input.put("displayName", field.getDisplayName());
            input.put("dataType", field.getDataType());
            input.put("required", field.isRequired());
            input.put("validationRule", field.getValidationRule());
            input.put("displayOrder", field.getDisplayOrder());
            return input;
        }).toList());
        return value;
    }
}
