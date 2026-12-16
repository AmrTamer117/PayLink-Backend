package com.paylink.wallet.controller;

import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.wallet.dto.AgentCashTopUpRequest;
import com.paylink.wallet.dto.CardTopUpRequest;
import com.paylink.wallet.dto.PagedTransactionHistoryResponse;
import com.paylink.wallet.dto.TopUpResponse;
import com.paylink.wallet.dto.WalletBalanceDto;
import com.paylink.wallet.model.TransactionType;
import com.paylink.wallet.service.WalletService;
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
public class WalletController {

    private final WalletService walletService;

    @GetMapping("/wallets/me")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ResponseEntity<WalletBalanceDto> getMyWallet(
            @AuthenticationPrincipal CustomUserDetails principal
    ) {
        return ResponseEntity.ok(walletService.getBalanceByUserId(principal.getUserId()));
    }

    @GetMapping("/wallets/me/transactions")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ResponseEntity<PagedTransactionHistoryResponse> getMyTransactions(
            @AuthenticationPrincipal CustomUserDetails principal,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) TransactionType entryType,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to
    ) {
        return ResponseEntity.ok(
                walletService.getTransactionHistory(principal.getUserId(), entryType, from, to, page, size)
        );
    }

    @GetMapping("/wallets/{customerId}")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'SUPPORT')")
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
    public ResponseEntity<TopUpResponse> topUpByCard(
            @AuthenticationPrincipal CustomUserDetails principal,
            @Valid @RequestBody CardTopUpRequest request
    ) {
        TopUpResponse response = walletService.topUpByCard(principal.getUserId(), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/agent/wallets/{customerId}/top-up/cash")
    @PreAuthorize("hasRole('AGENT')")
    public ResponseEntity<TopUpResponse> topUpByAgentCash(
            @PathVariable Long customerId,
            @AuthenticationPrincipal CustomUserDetails principal,
            @Valid @RequestBody AgentCashTopUpRequest request
    ) {
        TopUpResponse response = walletService.topUpByAgentCash(principal.getUserId(), customerId, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }
}
