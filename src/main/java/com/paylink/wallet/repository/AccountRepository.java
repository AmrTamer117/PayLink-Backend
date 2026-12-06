package com.paylink.wallet.repository;

import com.paylink.wallet.model.Account;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface AccountRepository extends JpaRepository<Account, Long> {

    boolean existsByPhoneNumber(String phoneNumber);

    boolean existsByEmailIgnoreCase(String email);

    Optional<Account> findByPhoneNumber(String phoneNumber);
}
