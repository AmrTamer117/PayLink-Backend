package com.paylink.wallet.controller;

import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.common.config.OpenApiConfig;
import com.paylink.wallet.dto.AgentCashTopUpRequest;
import com.paylink.wallet.dto.CardTopUpRequest;
import com.paylink.wallet.dto.PagedTransactionHistoryResponse;
import com.paylink.wallet.dto.TopUpResponse;
import com.paylink.wallet.dto.WalletBalanceDto;
import com.paylink.wallet.model.TransactionType;
import com.paylink.wallet.service.WalletService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
@Tag(name = "Wallets", description = "Wallet balances, ledger transaction history, and top-up endpoints")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
public class WalletController {

    private final WalletService walletService;

    @GetMapping("/wallets/me")
    @PreAuthorize("hasRole('CUSTOMER')")
    @Operation(
            summary = "Get current customer wallet balance",
            description = "Returns exact scale-2 availableBalance and heldBalance in EGP summed from ledger_entry."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Wallet balance retrieved"),
            @ApiResponse(responseCode = "401", description = "Authentication required"),
            @ApiResponse(responseCode = "403", description = "Customer role required")
    })
    public ResponseEntity<WalletBalanceDto> getMyWallet(
            @AuthenticationPrincipal CustomUserDetails principal
    ) {
        return ResponseEntity.ok(walletService.getBalanceByUserId(principal.getUserId()));
    }

    @GetMapping("/wallets/me/transactions")
    @PreAuthorize("hasRole('CUSTOMER')")
    @Operation(
            summary = "List current customer wallet transactions",
            description = "Returns reverse-chronological (created_at DESC, id DESC) paginated ledger entries, "
                    + "filterable by entryType and ISO-8601 date range (from/to)."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Paginated ledger history retrieved"),
            @ApiResponse(responseCode = "400", description = "Invalid pagination or date range parameters"),
            @ApiResponse(responseCode = "401", description = "Authentication required"),
            @ApiResponse(responseCode = "403", description = "Customer role required")
    })
    public ResponseEntity<PagedTransactionHistoryResponse> getMyTransactions(
            @AuthenticationPrincipal CustomUserDetails principal,
            @Parameter(description = "Zero-based page index")
            @RequestParam(defaultValue = "0") int page,
            @Parameter(description = "Page size (default 20, max 100)")
            @RequestParam(defaultValue = "20") int size,
            @Parameter(description = "Optional transaction type filter")
            @RequestParam(required = false) TransactionType entryType,
            @Parameter(description = "Optional inclusive start timestamp (ISO-8601 UTC)")
            @RequestParam(required = false) Instant from,
            @Parameter(description = "Optional inclusive end timestamp (ISO-8601 UTC)")
            @RequestParam(required = false) Instant to
    ) {
        return ResponseEntity.ok(
                walletService.getTransactionHistory(principal.getUserId(), entryType, from, to, page, size)
        );
    }

    @GetMapping("/wallets/{customerId}")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'SUPPORT')")
    @Operation(
            summary = "Get a customer's wallet balance (owner or Support)",
            description = "Allows the wallet owner or Support (read-only) to inspect balance. "
                    + "Cross-customer access returns 403 Forbidden."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Customer wallet balance retrieved"),
            @ApiResponse(responseCode = "401", description = "Authentication required"),
            @ApiResponse(responseCode = "403", description = "Cross-customer access denied"),
            @ApiResponse(responseCode = "404", description = "Customer wallet not found")
    })
    public ResponseEntity<WalletBalanceDto> getCustomerWallet(
            @PathVariable Long customerId,
            @AuthenticationPrincipal CustomUserDetails principal
    ) {
        return ResponseEntity.ok(
                walletService.getBalanceForActor(customerId, principal.getUserId(), principal.getRole())
        );
    }

    @PostMapping("/wallets/me/top-up/card")
    @PreAuthorize("hasRole('CUSTOMER')")
    @Operation(
            summary = "Top up customer wallet by card",
            description = "Validates amount within [TOPUP_MIN_AMOUNT, TOPUP_MAX_AMOUNT], simulates card authorization "
                    + "(cards ending in 0000 or simulateFailure=true decline cleanly), and appends TOP_UP + AUDIT_LOG."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Wallet topped up successfully"),
            @ApiResponse(responseCode = "400", description = "Validation or top-up bounds error"),
            @ApiResponse(responseCode = "401", description = "Authentication required"),
            @ApiResponse(responseCode = "403", description = "Customer role required"),
            @ApiResponse(responseCode = "422", description = "Card authorization declined")
    })
    public ResponseEntity<TopUpResponse> topUpByCard(
            @AuthenticationPrincipal CustomUserDetails principal,
            @Valid @RequestBody CardTopUpRequest request
    ) {
        TopUpResponse response = walletService.topUpByCard(principal.getUserId(), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/agent/wallets/{customerId}/top-up/cash")
    @PreAuthorize("hasRole('AGENT')")
    @Operation(
            summary = "Deposit cash into a customer wallet (Agent)",
            description = "Validates amount bounds and credits the target customer wallet with "
                    + "TopUpMethod.AGENT_CASH, performedByUserId = agentId, and an atomic AUDIT_LOG entry."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Cash deposit credited to customer wallet"),
            @ApiResponse(responseCode = "400", description = "Validation or top-up bounds error"),
            @ApiResponse(responseCode = "401", description = "Authentication required"),
            @ApiResponse(responseCode = "403", description = "Agent role required"),
            @ApiResponse(responseCode = "404", description = "Target customer or wallet not found")
    })
    public ResponseEntity<TopUpResponse> topUpByAgentCash(
            @PathVariable Long customerId,
            @AuthenticationPrincipal CustomUserDetails principal,
            @Valid @RequestBody AgentCashTopUpRequest request
    ) {
        TopUpResponse response = walletService.topUpByAgentCash(principal.getUserId(), customerId, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }
}
