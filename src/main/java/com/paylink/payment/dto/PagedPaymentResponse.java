package com.paylink.payment.dto;

import java.util.List;

public record PagedPaymentResponse(
        List<PaymentResponse> content,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean hasNext,
        boolean hasPrevious
) {
}
