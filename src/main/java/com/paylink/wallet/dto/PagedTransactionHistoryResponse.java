package com.paylink.wallet.dto;

import java.util.List;

public record PagedTransactionHistoryResponse(
        List<LedgerEntryResponse> content,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean hasNext,
        boolean hasPrevious
) {
}
