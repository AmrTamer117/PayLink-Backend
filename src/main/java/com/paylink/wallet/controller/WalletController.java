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
import org.springframework.http.ResponseEntity;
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
    public ResponseEntity<WalletBalanceDto> getMyWallet(
            @AuthenticationPrincipal CustomUserDetails principal
    ) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    @GetMapping("/wallets/me/transactions")
    public ResponseEntity<PagedTransactionHistoryResponse> getMyTransactions(
            @AuthenticationPrincipal CustomUserDetails principal,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) TransactionType entryType,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to
    ) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    @GetMapping("/wallets/{customerId}")
    public ResponseEntity<WalletBalanceDto> getCustomerWallet(
            @PathVariable Long customerId,
            @AuthenticationPrincipal CustomUserDetails principal
    ) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    @PostMapping("/wallets/me/top-up/card")
    public ResponseEntity<TopUpResponse> topUpByCard(
            @AuthenticationPrincipal CustomUserDetails principal,
            @Valid @RequestBody CardTopUpRequest request
    ) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    @PostMapping("/agent/wallets/{customerId}/top-up/cash")
    public ResponseEntity<TopUpResponse> topUpByAgentCash(
            @PathVariable Long customerId,
            @AuthenticationPrincipal CustomUserDetails principal,
            @Valid @RequestBody AgentCashTopUpRequest request
    ) {
        throw new UnsupportedOperationException("Not implemented yet");
    }
}
