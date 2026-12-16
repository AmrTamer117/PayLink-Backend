package com.paylink.biller.dto;

import com.paylink.biller.model.ProcessingMode;
import com.paylink.fee.model.FeeType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public final class CatalogRequests {

    private CatalogRequests() {
    }

    public record CreateBillerRequest(
            @NotBlank @Size(max = 50) String code,
            @NotBlank @Size(max = 100) String name,
            @NotBlank @Size(max = 50) String category,
            @NotNull ProcessingMode integrationType,
            @NotNull @Positive Integer timeoutSeconds,
            @NotEmpty @Valid List<ServiceRequest> services) {
    }

    public record UpdateBillerRequest(
            @NotBlank @Size(max = 50) String code,
            @NotBlank @Size(max = 100) String name,
            @NotBlank @Size(max = 50) String category,
            @NotNull ProcessingMode integrationType,
            @NotNull @Positive Integer timeoutSeconds) {
    }

    public record ServiceRequest(
            @NotBlank @Size(max = 100) String name,
            @NotNull @DecimalMin(value = "0.00") BigDecimal minAmount,
            @NotNull @DecimalMin(value = "0.01") BigDecimal maxAmount,
            @NotEmpty @Valid List<InputFieldRequest> inputFields,
            @NotNull @Valid FeeRuleRequest feeRule) {
    }

    public record InputFieldRequest(
            @NotBlank @Size(max = 64) String fieldName,
            @NotBlank @Size(max = 100) String displayName,
            @NotBlank @Size(max = 30) String dataType,
            boolean required,
            @Size(max = 255) String validationRule,
            @NotNull @Positive Integer displayOrder) {
    }

    public record FeeRuleRequest(
            @NotNull FeeType feeType,
            @DecimalMin(value = "0.00") BigDecimal fixedAmount,
            @DecimalMin(value = "0.00") BigDecimal percentageRate,
            @DecimalMin(value = "0.00") BigDecimal minFee,
            @DecimalMin(value = "0.00") BigDecimal tierThreshold,
            @DecimalMin(value = "0.00") BigDecimal feeAboveThreshold,
            Instant effectiveFrom,
            Instant effectiveTo) {
    }

    public record InputValuesRequest(
            java.util.Map<String, String> values) {
    }
}
