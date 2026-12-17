package com.paylink.wallet.dto;

import com.paylink.wallet.model.WalletType;

import java.math.BigDecimal;

public record WalletBalanceDto(
        Long walletId,
        Long userId,
        WalletType walletType,
        String currency,
        BigDecimal availableBalance,
        BigDecimal heldBalance
) {
}
