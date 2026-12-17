package com.paylink.wallet.dto;

import com.paylink.common.model.PreferredLanguage;
import com.paylink.wallet.model.AccountStatus;
import com.paylink.wallet.model.Role;
import com.paylink.wallet.model.VerificationLevel;

import java.math.BigDecimal;
import java.time.Instant;

public record AccountProfileResponse(
        Long userId,
        String fullName,
        String phoneNumber,
        String email,
        Role role,
        PreferredLanguage preferredLanguage,
        AccountStatus status,
        VerificationLevel verificationLevel,
        BigDecimal dailyLimit,
        Long walletId,
        Instant createdAt
) {
}
