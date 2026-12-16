package com.paylink.wallet.repository;

import com.paylink.wallet.model.BalanceBucket;
import com.paylink.wallet.model.LedgerEntry;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;

public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, Long> {

    @Query("SELECT COALESCE(SUM(e.amount), 0) FROM LedgerEntry e "
            + "WHERE e.walletId = :walletId AND e.balanceType = :balanceType")
    BigDecimal sumAmountByWalletIdAndBalanceType(
            @Param("walletId") Long walletId,
            @Param("balanceType") BalanceBucket balanceType
    );
}
