package com.paylink.wallet.repository;

import com.paylink.wallet.model.Wallet;
import com.paylink.wallet.model.WalletType;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface WalletRepository extends JpaRepository<Wallet, Long> {

    Optional<Wallet> findByUserId(Long userId);

    Optional<Wallet> findByWalletType(WalletType walletType);
}
