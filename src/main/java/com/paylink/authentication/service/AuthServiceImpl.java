package com.paylink.authentication.service;

import com.paylink.authentication.dto.AuthResponse;
import com.paylink.authentication.dto.LoginRequest;
import com.paylink.authentication.dto.RegisterRequest;
import com.paylink.authentication.exception.DuplicateAccountException;
import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.authentication.security.JwtTokenProvider;
import com.paylink.common.model.PreferredLanguage;
import com.paylink.common.service.AuditService;
import com.paylink.wallet.model.Account;
import com.paylink.wallet.model.Customer;
import com.paylink.wallet.repository.AccountRepository;
import com.paylink.wallet.service.WalletService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {

    private final AccountRepository accountRepository;
    private final WalletService walletService;
    private final AuditService auditService;
    private final PasswordEncoder passwordEncoder;
    private final AuthenticationManager authenticationManager;
    private final JwtTokenProvider jwtTokenProvider;

    @Override
    @Transactional
    public AuthResponse register(RegisterRequest request) {
        if (accountRepository.existsByPhoneNumber(request.phoneNumber())) {
            throw new DuplicateAccountException("An account with phone number " + request.phoneNumber() + " already exists");
        }
        if (accountRepository.existsByEmailIgnoreCase(request.email())) {
            throw new DuplicateAccountException("An account with email " + request.email() + " already exists");
        }

        PreferredLanguage language = request.preferredLanguage() != null
                ? request.preferredLanguage()
                : PreferredLanguage.EN;

        String hashedPassword = passwordEncoder.encode(request.password());

        // Creates Customer (BASIC tier, 5,000 EGP daily limit) + empty EGP Wallet
        Customer customer = walletService.createCustomerAccount(
                request.fullName().trim(),
                request.phoneNumber(),
                request.email().trim().toLowerCase(),
                hashedPassword,
                language
        );

        // Mandatory atomic audit log entry (Decision OQ-51)
        auditService.record(
                customer.getId(),
                "CUSTOMER_REGISTERED",
                "APP_USER",
                customer.getId(),
                null,
                Map.of(
                        "phoneNumber", customer.getPhoneNumber(),
                        "verificationLevel", customer.getVerificationLevel().name()
                ),
                "Customer self-registration with Basic wallet initialization"
        );

        return buildAuthResponse(new CustomUserDetails(customer));
    }

    @Override
    @Transactional
    public AuthResponse login(LoginRequest request) {
        Authentication authentication = authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(request.phoneNumber(), request.password())
        );

        CustomUserDetails userDetails = (CustomUserDetails) authentication.getPrincipal();

        Account account = accountRepository.findById(userDetails.getUserId())
                .orElseThrow(() -> new UsernameNotFoundException("Authenticated user not found"));
        account.setLastLoginAt(Instant.now());

        return buildAuthResponse(userDetails);
    }

    private AuthResponse buildAuthResponse(CustomUserDetails userDetails) {
        String accessToken = jwtTokenProvider.generateAccessToken(userDetails);

        return AuthResponse.builder()
                .accessToken(accessToken)
                .tokenType("Bearer")
                .expiresInSeconds(jwtTokenProvider.getAccessTokenExpirationSeconds())
                .userId(userDetails.getUserId())
                .fullName(userDetails.getFullName())
                .phoneNumber(userDetails.getPhoneNumber())
                .role(userDetails.getRole())
                .build();
    }
}