package com.paylink.authentication.dto;


import com.paylink.wallet.model.Role;
import lombok.Builder;

@Builder
public record AuthResponse(
        String accessToken,
        String tokenType,
        long expiresInSeconds,
        Long userId,
        String fullName,
        String phoneNumber,
        Role role
) {}
