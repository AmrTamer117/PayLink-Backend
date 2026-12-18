package com.paylink.wallet.dto;

import com.paylink.wallet.model.AccountStatus;

import java.time.Instant;

public record AccountBlockStatusResponse(
        Long customerId,
        String fullName,
        String phoneNumber,
        AccountStatus status,
        boolean manuallyBlocked,
        Instant blockedUntil,
        String action,
        String reason,
        Long performedByUserId,
        Instant updatedAt
) {
}
