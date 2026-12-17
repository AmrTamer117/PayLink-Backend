package com.paylink.reconciliation.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

public record RunReconciliationRequest(
        @NotNull(message = "billerId is required")
        Long billerId,

        @NotNull(message = "businessDate is required")
        LocalDate businessDate,

        @NotNull(message = "content is required")
        String content,

        @Size(max = 255, message = "fileName must not exceed 255 characters")
        String fileName,

        @Size(max = 20, message = "fileType must not exceed 20 characters")
        String fileType
) {
}
