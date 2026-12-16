package com.paylink.wallet.service;

import com.paylink.common.model.PreferredLanguage;
import com.paylink.common.service.AuditService;
import com.paylink.wallet.model.Customer;
import com.paylink.wallet.model.Role;
import com.paylink.wallet.model.VerificationLevel;
import com.paylink.wallet.model.Wallet;
import com.paylink.wallet.model.WalletType;
import com.paylink.wallet.repository.AccountRepository;
import com.paylink.wallet.repository.LedgerEntryRepository;
import com.paylink.wallet.repository.WalletRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

@Service
@RequiredArgsConstructor
public class WalletService {

    private final AccountRepository accountRepository;
    private final WalletRepository walletRepository;
    private final LedgerEntryRepository ledgerEntryRepository;
    private final AuditService auditService;

    @Transactional
    public Customer createCustomerAccount(String fullName, String phoneNumber, String email,
                                          String passwordHash, PreferredLanguage language) {
        Customer customer = Customer.builder()
                .role(Role.CUSTOMER)
                .fullName(fullName)
                .phoneNumber(phoneNumber)
                .email(email)
                .passwordHash(passwordHash)
                .preferredLanguage(language)
                .verificationLevel(VerificationLevel.BASIC)
                .build();
        customer = accountRepository.save(customer);

        Wallet wallet = Wallet.builder()
                .userId(customer.getId())
                .walletType(WalletType.CUSTOMER)
                .build();
        walletRepository.save(wallet);

        return customer;
    }

    public void holdFunds(Long walletId, Long paymentId, Long performedByUserId,
                          BigDecimal totalAmount, String reason) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    public void captureFunds(Long walletId, Long paymentId, Long performedByUserId,
                             BigDecimal totalAmount, BigDecimal serviceFee, String reason) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    public void releaseFunds(Long walletId, Long paymentId, Long performedByUserId,
                             BigDecimal totalAmount, String reason) {
        throw new UnsupportedOperationException("Not implemented yet");
    }
}
