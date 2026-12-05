package com.paylink.authentication.dto;

import com.paylink.common.model.PreferredLanguage;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
        @NotBlank(message = "Full name is required")
        @Size(min = 2, max = 100, message = "Full name must be between 2 and 100 characters")
        @Pattern(regexp = "^[A-Za-z\\u0600-\\u06FF\\s]{2,100}$", message = "Full name must contain only alphabetic characters and spaces")
        String fullName,

        @NotBlank(message = "Phone number is required")
        @Pattern(regexp = "^01[0125][0-9]{8}$", message = "Phone number must be a valid 11-digit Egyptian mobile number")
        String phoneNumber,

        @NotBlank(message = "Email is required")
        @Email(message = "Email format is invalid")
        @Size(max = 255, message = "Email must not exceed 255 characters")
        String email,

        @NotBlank(message = "Password is required")
        @Pattern(
                regexp = "^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d).{8,100}$",
                message = "Password must be at least 8 characters and include uppercase, lowercase, and a digit"
        )
        String password,

        PreferredLanguage preferredLanguage
) {}