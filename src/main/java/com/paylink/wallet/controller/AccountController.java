package com.paylink.wallet.controller;

import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.common.config.OpenApiConfig;
import com.paylink.wallet.dto.AccountBlockRequest;
import com.paylink.wallet.dto.AccountBlockStatusResponse;
import com.paylink.wallet.dto.AccountProfileResponse;
import com.paylink.wallet.service.WalletService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
@Tag(name = "Accounts", description = "Authenticated user account profile, tier limits, and Support block controls")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
public class AccountController {

    private final WalletService walletService;

    @GetMapping("/accounts/me")
    @PreAuthorize("isAuthenticated()")
    @Operation(
            summary = "Get authenticated account profile",
            description = "Returns the current user's profile, customer verificationLevel, and configured daily limit."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Profile retrieved successfully"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
            @ApiResponse(responseCode = "404", description = "Account not found")
    })
    public ResponseEntity<AccountProfileResponse> getMyProfile(
            @AuthenticationPrincipal CustomUserDetails principal
    ) {
        return ResponseEntity.ok(walletService.getAccountProfile(principal.getUserId()));
    }

    @PatchMapping("/support/accounts/{customerId}/block")
    @PreAuthorize("hasAnyRole('SUPPORT', 'ADMIN')")
    @Operation(
            summary = "Manually block a customer account (Support/Admin)",
            description = "Suspends a customer account (persistent until unblocked) with mandatory audit logging. "
                    + "Blocked customers keep read-only access to wallet balance and history while outgoing payments "
                    + "and top-ups are blocked; in-flight holds remain untouched (FR-21)."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Customer account blocked and audited"),
            @ApiResponse(responseCode = "400", description = "Missing or invalid audit reason"),
            @ApiResponse(responseCode = "401", description = "Authentication required"),
            @ApiResponse(responseCode = "403", description = "Support or Admin role required"),
            @ApiResponse(responseCode = "404", description = "Customer account not found"),
            @ApiResponse(responseCode = "409", description = "Customer account is already blocked")
    })
    public ResponseEntity<AccountBlockStatusResponse> blockCustomerAccount(
            @PathVariable Long customerId,
            @AuthenticationPrincipal CustomUserDetails principal,
            @Valid @RequestBody AccountBlockRequest request
    ) {
        return ResponseEntity.ok(
                walletService.blockCustomerAccount(customerId, principal.getUserId(), request.reason())
        );
    }

    @PatchMapping("/support/accounts/{customerId}/unblock")
    @PreAuthorize("hasAnyRole('SUPPORT', 'ADMIN')")
    @Operation(
            summary = "Unblock a customer account (Support/Admin)",
            description = "Restores an active customer account by clearing both manual blocks and any active "
                    + "temporary velocity lock with mandatory audit logging (FR-21)."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Customer account unblocked and audited"),
            @ApiResponse(responseCode = "400", description = "Missing or invalid audit reason"),
            @ApiResponse(responseCode = "401", description = "Authentication required"),
            @ApiResponse(responseCode = "403", description = "Support or Admin role required"),
            @ApiResponse(responseCode = "404", description = "Customer account not found"),
            @ApiResponse(responseCode = "409", description = "Customer account is not currently blocked")
    })
    public ResponseEntity<AccountBlockStatusResponse> unblockCustomerAccount(
            @PathVariable Long customerId,
            @AuthenticationPrincipal CustomUserDetails principal,
            @Valid @RequestBody AccountBlockRequest request
    ) {
        return ResponseEntity.ok(
                walletService.unblockCustomerAccount(customerId, principal.getUserId(), request.reason())
        );
    }
}
