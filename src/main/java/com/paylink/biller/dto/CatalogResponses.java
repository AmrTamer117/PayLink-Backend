package com.paylink.biller.dto;

import com.paylink.biller.model.BillerStatus;
import com.paylink.biller.model.ProcessingMode;
import com.paylink.fee.model.FeeType;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class CatalogResponses {

    private CatalogResponses() {
    }

    public record BillerView(
            Long id,
            String code,
            String name,
            String category,
            ProcessingMode integrationType,
            int timeoutSeconds,
            BillerStatus status,
            List<ServiceView> services) {
    }

    public record ServiceView(
            Long id,
            String name,
            BigDecimal minAmount,
            BigDecimal maxAmount,
            BillerStatus status,
            List<InputFieldView> inputFields,
            List<FeeRuleView> feeRules) {
    }

    public record InputFieldView(
            String fieldName,
            String displayName,
            String dataType,
            boolean required,
            String validationRule,
            int displayOrder) {
    }

    public record FeeRuleView(
            FeeType feeType,
            BigDecimal fixedAmount,
            BigDecimal percentageRate,
            BigDecimal minFee,
            BigDecimal tierThreshold,
            BigDecimal feeAboveThreshold,
            Instant effectiveFrom,
            Instant effectiveTo) {
    }

    public record InputValidationResponse(boolean valid, Map<String, String> errors) {
    }
}
