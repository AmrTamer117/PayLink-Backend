package com.paylink.biller.service.impl;

import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.biller.dto.request.CreateBillerRequest;
import com.paylink.biller.dto.request.CreateServiceRequest;
import com.paylink.biller.dto.request.InputFieldRequest;
import com.paylink.biller.dto.request.UpdateBillerRequest;
import com.paylink.biller.dto.response.BillerDetailResponse;
import com.paylink.biller.dto.response.BillerSummaryResponse;
import com.paylink.biller.dto.response.CategorizedBillersResponse;
import com.paylink.biller.dto.response.InputFieldResponse;
import com.paylink.biller.dto.response.ServiceResponse;
import com.paylink.biller.model.Biller;
import com.paylink.biller.model.BillerService;
import com.paylink.biller.model.BillerStatus;
import com.paylink.biller.model.InputField;
import com.paylink.biller.model.ProcessingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import com.paylink.biller.exception.CatalogConflictException;
import com.paylink.biller.exception.CatalogNotFoundException;
import com.paylink.biller.exception.CatalogValidationException;
import com.paylink.biller.repository.BillerRepository;
import com.paylink.biller.repository.BillerServiceRepository;
import com.paylink.biller.service.CatalogService;
import com.paylink.common.service.AuditService;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;

@Service
public class CatalogServiceImpl implements CatalogService {

    private static final Set<String> VALID_DATA_TYPES = Set.of("STRING", "INTEGER", "DECIMAL", "BOOLEAN");

    private final BillerRepository billerRepository;
    private final BillerServiceRepository billerServiceRepository;
    private final AuditService auditService;

    public CatalogServiceImpl(
            BillerRepository billerRepository,
            BillerServiceRepository billerServiceRepository,
            AuditService auditService) {
        this.billerRepository = billerRepository;
        this.billerServiceRepository = billerServiceRepository;
        this.auditService = auditService;
    }

    @Override
    @Transactional(readOnly = true)
    public CategorizedBillersResponse listActiveBillers(String category) {
        List<Biller> activeBillers = (category != null && !category.isBlank())
                ? billerRepository.findAllByStatusAndCategoryIgnoreCaseOrderByNameAsc(
                BillerStatus.ACTIVE, category.trim())
                : billerRepository.findAllByStatusOrderByCategoryAscNameAsc(BillerStatus.ACTIVE);

        List<BillerSummaryResponse> summaries = activeBillers.stream()
                .map(this::toSummaryResponse)
                .toList();

        Map<String, List<BillerSummaryResponse>> grouped = summaries.stream()
                .collect(Collectors.groupingBy(
                        BillerSummaryResponse::category,
                        LinkedHashMap::new,
                        Collectors.toList()
                ));

        return new CategorizedBillersResponse(summaries.size(), grouped, summaries);
    }

    @Override
    @Transactional(readOnly = true)
    public BillerDetailResponse getActiveBillerDetails(Long billerId) {
        Biller biller = getActiveBiller(billerId);
        List<BillerService> activeServices = billerServiceRepository
                .findAllByBillerIdAndStatusOrderByIdAsc(biller.getId(), BillerStatus.ACTIVE);

        return toDetailResponse(biller, activeServices);
    }

    @Override
    @Transactional
    public BillerDetailResponse createBiller(CreateBillerRequest request) {
        validateUniqueBiller(request.code(), request.name(), null);
        ProcessingMode mode = parseIntegrationType(request.integrationType());

        Biller biller = new Biller();
        biller.setCode(request.code().trim().toUpperCase());
        biller.setName(request.name().trim());
        biller.setCategory(request.category().trim());
        biller.setIntegrationType(mode);
        biller.setTimeoutSeconds(request.timeoutSeconds());
        biller.setStatus(BillerStatus.ACTIVE);
        biller.setCreatedAt(Instant.now());

        Biller savedBiller = billerRepository.save(biller);

        List<BillerService> createdServices = new ArrayList<>();
        if (request.services() != null && !request.services().isEmpty()) {
            Set<String> seenServiceNames = new HashSet<>();
            for (CreateServiceRequest serviceReq : request.services()) {
                String normalizedServiceName = serviceReq.name().trim().toLowerCase();
                if (!seenServiceNames.add(normalizedServiceName)) {
                    throw new CatalogValidationException(
                            "Duplicate service name in request",
                            Map.of("services", "Duplicate service name: " + serviceReq.name())
                    );
                }
                createdServices.add(buildAndSaveService(savedBiller, serviceReq));
            }
        }

        String auditReason = resolveReason(request.reason(), "Created biller " + savedBiller.getCode());
        auditService.record(
                currentUserId(),
                "CREATE_BILLER",
                "BILLER",
                savedBiller.getId(),
                null,
                billerSnapshot(savedBiller),
                auditReason
        );

        return toDetailResponse(savedBiller, createdServices);
    }

    @Override
    @Transactional
    public BillerDetailResponse updateBiller(Long billerId, UpdateBillerRequest request) {
        Biller biller = billerRepository.findById(billerId)
                .orElseThrow(() -> new CatalogNotFoundException("Biller not found with id: " + billerId));

        validateUniqueBiller(request.code(), request.name(), billerId);
        ProcessingMode mode = parseIntegrationType(request.integrationType());

        Map<String, Object> oldSnapshot = billerSnapshot(biller);

        biller.setCode(request.code().trim().toUpperCase());
        biller.setName(request.name().trim());
        biller.setCategory(request.category().trim());
        biller.setIntegrationType(mode);
        biller.setTimeoutSeconds(request.timeoutSeconds());

        Biller updatedBiller = billerRepository.save(biller);

        String auditReason = resolveReason(request.reason(), "Updated biller " + updatedBiller.getCode());
        auditService.record(
                currentUserId(),
                "UPDATE_BILLER",
                "BILLER",
                updatedBiller.getId(),
                oldSnapshot,
                billerSnapshot(updatedBiller),
                auditReason
        );

        List<BillerService> services = billerServiceRepository
                .findAllByBillerIdAndStatusOrderByIdAsc(updatedBiller.getId(), BillerStatus.ACTIVE);
        return toDetailResponse(updatedBiller, services);
    }

    @Override
    @Transactional
    public BillerDetailResponse disableBiller(Long billerId, String reason) {
        Biller biller = billerRepository.findById(billerId)
                .orElseThrow(() -> new CatalogNotFoundException("Biller not found with id: " + billerId));

        if (biller.getStatus() == BillerStatus.DISABLED) {
            throw new CatalogConflictException("Biller is already disabled: " + biller.getCode());
        }

        biller.setStatus(BillerStatus.DISABLED);
        Biller savedBiller = billerRepository.save(biller);

        List<BillerService> activeServices = billerServiceRepository
                .findAllByBillerIdAndStatusOrderByIdAsc(billerId, BillerStatus.ACTIVE);
        for (BillerService service : activeServices) {
            service.setStatus(BillerStatus.DISABLED);
        }
        billerServiceRepository.saveAll(activeServices);

        String auditReason = resolveReason(reason, "Disabled biller " + savedBiller.getCode());
        auditService.record(
                currentUserId(),
                "DISABLE_BILLER",
                "BILLER",
                savedBiller.getId(),
                Map.of("status", BillerStatus.ACTIVE.name()),
                Map.of("status", BillerStatus.DISABLED.name()),
                auditReason
        );

        return toDetailResponse(savedBiller, List.of());
    }

    @Override
    @Transactional
    public ServiceResponse addService(Long billerId, CreateServiceRequest request) {
        Biller biller = billerRepository.findById(billerId)
                .orElseThrow(() -> new CatalogNotFoundException("Biller not found with id: " + billerId));

        if (biller.getStatus() != BillerStatus.ACTIVE) {
            throw new CatalogValidationException(
                    "Cannot add service to a disabled biller",
                    Map.of("billerId", "Biller " + biller.getCode() + " is currently disabled")
            );
        }

        if (billerServiceRepository.existsByBillerIdAndNameIgnoreCase(billerId, request.name().trim())) {
            throw new CatalogValidationException(
                    "Service already exists for this biller",
                    Map.of("name", "Service '" + request.name().trim() + "' already exists under biller " + biller.getCode())
            );
        }

        BillerService savedService = buildAndSaveService(biller, request);

        String auditReason = resolveReason(
                request.reason(),
                "Added service '" + savedService.getName() + "' to biller " + biller.getCode()
        );
        auditService.record(
                currentUserId(),
                "CREATE_SERVICE",
                "SERVICE",
                savedService.getId(),
                null,
                serviceSnapshot(savedService),
                auditReason
        );

        return toServiceResponse(savedService);
    }

    @Override
    @Transactional
    public ServiceResponse disableService(Long serviceId, String reason) {
        BillerService service = billerServiceRepository.findById(serviceId)
                .orElseThrow(() -> new CatalogNotFoundException("Service not found with id: " + serviceId));

        if (service.getStatus() == BillerStatus.DISABLED) {
            throw new CatalogConflictException("Service is already disabled: " + service.getName());
        }

        service.setStatus(BillerStatus.DISABLED);
        BillerService savedService = billerServiceRepository.save(service);

        String auditReason = resolveReason(reason, "Disabled service '" + savedService.getName() + "'");
        auditService.record(
                currentUserId(),
                "DISABLE_SERVICE",
                "SERVICE",
                savedService.getId(),
                Map.of("status", BillerStatus.ACTIVE.name()),
                Map.of("status", BillerStatus.DISABLED.name()),
                auditReason
        );

        return toServiceResponse(savedService);
    }

    // =========================================================================
    // Internal Methods for Payment & Integration Modules
    // =========================================================================

    @Override
    @Transactional(readOnly = true)
    public Biller getActiveBiller(Long billerId) {
        return billerRepository.findByIdAndStatus(billerId, BillerStatus.ACTIVE)
                .orElseThrow(() -> new CatalogNotFoundException(
                        "Active biller not found with id: " + billerId));
    }

    @Override
    @Transactional(readOnly = true)
    public BillerService getActiveService(Long serviceId) {
        BillerService service = billerServiceRepository.findByIdAndStatus(serviceId, BillerStatus.ACTIVE)
                .orElseThrow(() -> new CatalogNotFoundException(
                        "Active service not found with id: " + serviceId));

        if (service.getBiller() == null || service.getBiller().getStatus() != BillerStatus.ACTIVE) {
            throw new CatalogNotFoundException(
                    "Parent biller for service " + serviceId + " is disabled or unavailable");
        }
        return service;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Biller> findBillerById(Long billerId) {
        if (billerId == null) {
            return Optional.empty();
        }
        return billerRepository.findById(billerId);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<BillerService> findServiceById(Long serviceId) {
        if (serviceId == null) {
            return Optional.empty();
        }
        return billerServiceRepository.findById(serviceId);
    }

    @Override
    public void validateInputValues(BillerService service, Map<String, Object> inputValues) {
        Map<String, Object> safeInputs = (inputValues != null) ? inputValues : Map.of();
        Map<String, String> fieldErrors = new LinkedHashMap<>();

        List<InputField> orderedFields = getOrderedInputFields(service);

        for (InputField field : orderedFields) {
            String key = field.getFieldName();
            Object rawValue = safeInputs.get(key);
            boolean isMissing = (rawValue == null || rawValue.toString().isBlank());

            if (field.isRequired() && isMissing) {
                fieldErrors.put(key, field.getDisplayName() + " (" + key + ") is required");
                continue;
            }

            if (isMissing) {
                continue;
            }

            String stringValue = rawValue.toString().trim();

            if (!matchesDataType(field.getDataType(), stringValue)) {
                fieldErrors.put(key, field.getDisplayName() + " must be a valid " + field.getDataType());
                continue;
            }

            if (field.getValidationRule() != null && !field.getValidationRule().isBlank()) {
                if (!Pattern.matches(field.getValidationRule(), stringValue)) {
                    fieldErrors.put(key, field.getDisplayName() + " format is invalid");
                }
            }
        }

        if (!fieldErrors.isEmpty()) {
            throw new CatalogValidationException("Invalid service input values", fieldErrors);
        }
    }

    // =========================================================================
    // Validation & Mapping Helpers
    // =========================================================================

    private BillerService buildAndSaveService(Biller biller, CreateServiceRequest request) {
        validateAmountBounds(request.minAmount(), request.maxAmount());

        BillerService service = new BillerService();
        service.setBiller(biller);
        service.setName(request.name().trim());
        service.setMinAmount(request.minAmount());
        service.setMaxAmount(request.maxAmount());
        service.setStatus(BillerStatus.ACTIVE);
        service.setCreatedAt(Instant.now());

        List<InputField> fields = buildInputFields(service, request.inputFields());
        service.setInputFields(fields);

        return billerServiceRepository.save(service);
    }

    private List<InputField> buildInputFields(BillerService service, List<InputFieldRequest> fieldRequests) {
        if (fieldRequests == null || fieldRequests.isEmpty()) {
            return new ArrayList<>();
        }

        Map<String, String> errors = new LinkedHashMap<>();
        Set<String> seenNames = new HashSet<>();
        List<InputField> entities = new ArrayList<>();

        for (InputFieldRequest req : fieldRequests) {
            String normalizedName = req.fieldName().trim();
            if (!seenNames.add(normalizedName.toLowerCase())) {
                errors.put("inputFields." + normalizedName, "Duplicate input field name: " + normalizedName);
            }

            String dataType = req.dataType().trim().toUpperCase();
            if (!VALID_DATA_TYPES.contains(dataType)) {
                errors.put("inputFields." + normalizedName + ".dataType",
                        "Unsupported dataType '" + req.dataType() + "'. Allowed: " + VALID_DATA_TYPES);
            }

            if (req.validationRule() != null && !req.validationRule().isBlank()) {
                try {
                    Pattern.compile(req.validationRule());
                } catch (PatternSyntaxException ex) {
                    errors.put("inputFields." + normalizedName + ".validationRule",
                            "Invalid regex pattern: " + ex.getDescription());
                }
            }

            InputField field = new InputField();
            field.setService(service);
            field.setFieldName(normalizedName);
            field.setDisplayName(req.displayName().trim());
            field.setDataType(dataType);
            field.setRequired(Boolean.TRUE.equals(req.required()));
            field.setValidationRule(req.validationRule());
            field.setDisplayOrder(req.displayOrder());
            entities.add(field);
        }

        if (!errors.isEmpty()) {
            throw new CatalogValidationException("Invalid input field configuration", errors);
        }

        entities.sort(Comparator.comparingInt(InputField::getDisplayOrder));
        return entities;
    }

    private void validateUniqueBiller(String code, String name, Long excludeId) {
        Map<String, String> errors = new LinkedHashMap<>();
        String trimmedCode = code.trim();
        String trimmedName = name.trim();

        boolean codeExists = (excludeId == null)
                ? billerRepository.existsByCodeIgnoreCase(trimmedCode)
                : billerRepository.existsByCodeIgnoreCaseAndIdNot(trimmedCode, excludeId);

        boolean nameExists = (excludeId == null)
                ? billerRepository.existsByNameIgnoreCase(trimmedName)
                : billerRepository.existsByNameIgnoreCaseAndIdNot(trimmedName, excludeId);

        if (codeExists) {
            errors.put("code", "Biller code '" + trimmedCode + "' already exists");
        }
        if (nameExists) {
            errors.put("name", "Biller name '" + trimmedName + "' already exists");
        }

        if (!errors.isEmpty()) {
            throw new CatalogValidationException("Biller uniqueness validation failed", errors);
        }
    }

    private void validateAmountBounds(BigDecimal minAmount, BigDecimal maxAmount) {
        Map<String, String> errors = new LinkedHashMap<>();
        if (minAmount == null || minAmount.compareTo(BigDecimal.ZERO) <= 0) {
            errors.put("minAmount", "Minimum amount must be greater than 0");
        }
        if (maxAmount == null || maxAmount.compareTo(BigDecimal.ZERO) <= 0) {
            errors.put("maxAmount", "Maximum amount must be greater than 0");
        }
        if (minAmount != null && maxAmount != null && minAmount.compareTo(maxAmount) > 0) {
            errors.put("minAmount", "Minimum amount (" + minAmount + ") must be <= maximum amount (" + maxAmount + ")");
        }
        if (!errors.isEmpty()) {
            throw new CatalogValidationException("Invalid service amount range", errors);
        }
    }

    private ProcessingMode parseIntegrationType(String integrationType) {
        try {
            return ProcessingMode.valueOf(integrationType.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new CatalogValidationException(
                    "Invalid integration type",
                    Map.of("integrationType", "Allowed values: " + Arrays.toString(ProcessingMode.values()))
            );
        }
    }

    private boolean matchesDataType(String dataType, String value) {
        if (dataType == null) {
            return true;
        }
        return switch (dataType.toUpperCase()) {
            case "STRING" -> true;
            case "INTEGER" -> {
                try {
                    Long.parseLong(value);
                    yield true;
                } catch (NumberFormatException ex) {
                    yield false;
                }
            }
            case "DECIMAL" -> {
                try {
                    new BigDecimal(value);
                    yield true;
                } catch (NumberFormatException ex) {
                    yield false;
                }
            }
            case "BOOLEAN" -> "true".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value);
            default -> false;
        };
    }

    private List<InputField> getOrderedInputFields(BillerService service) {
        if (service.getInputFields() == null) {
            return List.of();
        }
        return service.getInputFields().stream()
                .sorted(Comparator.comparingInt(InputField::getDisplayOrder))
                .toList();
    }

    private BillerSummaryResponse toSummaryResponse(Biller biller) {
        return new BillerSummaryResponse(
                biller.getId(),
                biller.getCode(),
                biller.getName(),
                biller.getCategory(),
                biller.getIntegrationType().name(),
                biller.getTimeoutSeconds(),
                biller.getStatus().name()
        );
    }

    private BillerDetailResponse toDetailResponse(Biller biller, List<BillerService> services) {
        List<ServiceResponse> serviceResponses = services.stream()
                .map(this::toServiceResponse)
                .toList();

        return new BillerDetailResponse(
                biller.getId(),
                biller.getCode(),
                biller.getName(),
                biller.getCategory(),
                biller.getIntegrationType().name(),
                biller.getTimeoutSeconds(),
                biller.getStatus().name(),
                serviceResponses
        );
    }

    private ServiceResponse toServiceResponse(BillerService service) {
        List<InputFieldResponse> fields = getOrderedInputFields(service).stream()
                .map(f -> new InputFieldResponse(
                        f.getId(),
                        f.getFieldName(),
                        f.getDisplayName(),
                        f.getDataType(),
                        f.isRequired(),
                        f.getValidationRule(),
                        f.getDisplayOrder()
                ))
                .toList();

        return new ServiceResponse(
                service.getId(),
                service.getName(),
                service.getMinAmount(),
                service.getMaxAmount(),
                service.getStatus().name(),
                fields
        );
    }

    private Map<String, Object> billerSnapshot(Biller biller) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("code", biller.getCode());
        snapshot.put("name", biller.getName());
        snapshot.put("category", biller.getCategory());
        snapshot.put("integrationType", biller.getIntegrationType().name());
        snapshot.put("timeoutSeconds", biller.getTimeoutSeconds());
        snapshot.put("status", biller.getStatus().name());
        return snapshot;
    }

    private Map<String, Object> serviceSnapshot(BillerService service) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("billerId", service.getBiller().getId());
        snapshot.put("name", service.getName());
        snapshot.put("minAmount", service.getMinAmount());
        snapshot.put("maxAmount", service.getMaxAmount());
        snapshot.put("status", service.getStatus().name());
        return snapshot;
    }

    private Long currentUserId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            return null;
        }
        Object principal = auth.getPrincipal();
        if (principal instanceof CustomUserDetails userDetails) {
            return userDetails.getUserId();
        }
        if (principal instanceof Long id) {
            return id;
        }
        try {
            return Long.parseLong(auth.getName());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private String resolveReason(String providedReason, String defaultReason) {
        return (providedReason != null && !providedReason.isBlank()) ? providedReason.trim() : defaultReason;
    }
}