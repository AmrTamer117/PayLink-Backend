package com.paylink.wallet.service;

import com.paylink.common.model.PreferredLanguage;
import com.paylink.wallet.model.Customer;
import com.paylink.wallet.model.Role;
import com.paylink.wallet.model.VerificationLevel;
import com.paylink.wallet.model.Wallet;
import com.paylink.wallet.model.WalletType;
import com.paylink.wallet.repository.AccountRepository;
import com.paylink.wallet.repository.WalletRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class WalletService {

    private final AccountRepository accountRepository;
    private final WalletRepository walletRepository;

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
}
