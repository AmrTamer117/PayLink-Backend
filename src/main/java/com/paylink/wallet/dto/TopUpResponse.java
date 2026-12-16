package com.paylink.wallet.dto;

import com.paylink.wallet.model.TopUpMethod;

import java.math.BigDecimal;
import java.time.Instant;

public record TopUpResponse(
        Long entryId,
        Long walletId,
        BigDecimal amount,
        TopUpMethod topupMethod,
        BigDecimal availableBalance,
        BigDecimal heldBalance,
        String currency,
        Instant createdAt
) {
}
