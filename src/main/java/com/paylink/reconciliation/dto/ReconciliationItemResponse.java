package com.paylink.reconciliation.dto;

import com.paylink.reconciliation.model.ReconciliationItem;
import com.paylink.reconciliation.model.ReviewStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

public record ReconciliationItemResponse(
        Long id,
        Long reportId,
        Long paymentId,
        String paymentReference,
        String billerReference,
        String internalStatus,
        String billerStatus,
        BigDecimal internalAmount,
        BigDecimal billerAmount,
        String discrepancyType,
        Map<String, Object> billerRecord,
        ReviewStatus reviewStatus,
        Long reviewedBy,
        String reviewNote,
        Instant reviewedAt
) {
    public static ReconciliationItemResponse from(ReconciliationItem item) {
        return new ReconciliationItemResponse(
                item.getId(),
                item.getReport() != null ? item.getReport().getId() : null,
                item.getPaymentId(),
                item.getPaymentReference(),
                item.getBillerReference(),
                item.getInternalStatus(),
                item.getBillerStatus(),
                item.getInternalAmount(),
                item.getBillerAmount(),
                item.getDiscrepancyType(),
                item.getBillerRecord(),
                item.getReviewStatus(),
                item.getReviewedBy(),
                item.getReviewNote(),
                item.getReviewedAt()
        );
    }
}
