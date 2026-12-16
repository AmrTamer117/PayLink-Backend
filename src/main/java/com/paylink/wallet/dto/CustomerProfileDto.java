package com.paylink.wallet.dto;

import com.paylink.common.model.PreferredLanguage;
import com.paylink.wallet.model.AccountStatus;
import com.paylink.wallet.model.VerificationLevel;

import java.time.Instant;

public record CustomerProfileDto(
        Long userId,
        Long walletId,
        String fullName,
        String phoneNumber,
        String email,
        PreferredLanguage preferredLanguage,
        AccountStatus status,
        VerificationLevel verificationLevel,
        boolean manuallyBlocked,
        Instant blockedUntil
) {
}
