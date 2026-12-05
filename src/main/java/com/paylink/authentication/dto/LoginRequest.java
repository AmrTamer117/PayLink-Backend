package com.paylink.authentication.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record LoginRequest(
        @NotBlank(message = "Phone number is required")
        @Pattern(regexp = "^01[0125][0-9]{8}$", message = "Phone number must be a valid 11-digit Egyptian mobile number")
        String phoneNumber,

        @NotBlank(message = "Password is required")
        String password
) {}
