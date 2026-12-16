package com.paylink.wallet.dto;

import com.paylink.wallet.model.BalanceBucket;
import com.paylink.wallet.model.LedgerEntry;
import com.paylink.wallet.model.TopUpMethod;
import com.paylink.wallet.model.TransactionType;

import java.math.BigDecimal;
import java.time.Instant;

public record LedgerEntryResponse(
        Long entryId,
        Long walletId,
        Long paymentId,
        TransactionType entryType,
        BalanceBucket balanceType,
        TopUpMethod topupMethod,
        BigDecimal amount,
        String reason,
        Instant createdAt
) {
    public static LedgerEntryResponse from(LedgerEntry entry) {
        return new LedgerEntryResponse(
                entry.getId(),
                entry.getWalletId(),
                entry.getPaymentId(),
                entry.getEntryType(),
                entry.getBalanceType(),
                entry.getTopupMethod(),
                entry.getAmount(),
                entry.getReason(),
                entry.getCreatedAt()
        );
    }
}
