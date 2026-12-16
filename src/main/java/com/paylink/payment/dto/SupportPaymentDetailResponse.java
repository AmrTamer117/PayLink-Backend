package com.paylink.payment.dto;

import com.paylink.wallet.dto.LedgerEntryResponse;

import java.util.List;

public record SupportPaymentDetailResponse(
        PaymentResponse payment,
        List<PaymentTransitionResponse> transitions,
        List<LedgerEntryResponse> ledgerEntries
) {
}
