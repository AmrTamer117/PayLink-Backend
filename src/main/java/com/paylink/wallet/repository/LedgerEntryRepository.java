package com.paylink.wallet.repository;

import com.paylink.wallet.model.BalanceBucket;
import com.paylink.wallet.model.LedgerEntry;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.List;

public interface LedgerEntryRepository extends Repository<LedgerEntry, Long> {

    LedgerEntry save(LedgerEntry entry);

    <S extends LedgerEntry> List<S> saveAll(Iterable<S> entries);

    @Query("SELECT COALESCE(SUM(e.amount), 0) FROM LedgerEntry e "
            + "WHERE e.walletId = :walletId AND e.balanceType = :balanceType")
    BigDecimal sumAmountByWalletIdAndBalanceType(
            @Param("walletId") Long walletId,
            @Param("balanceType") BalanceBucket balanceType
    );

    @Query("SELECT COALESCE(SUM(e.amount), 0) FROM LedgerEntry e "
            + "WHERE e.walletId = :walletId "
            + "AND e.balanceType = com.paylink.wallet.model.BalanceBucket.AVAILABLE")
    BigDecimal sumAvailableBalance(@Param("walletId") Long walletId);

    @Query("SELECT COALESCE(SUM(e.amount), 0) FROM LedgerEntry e "
            + "WHERE e.walletId = :walletId "
            + "AND e.balanceType = com.paylink.wallet.model.BalanceBucket.HELD")
    BigDecimal sumHeldBalance(@Param("walletId") Long walletId);

    List<LedgerEntry> findByPaymentIdOrderByCreatedAtAsc(Long paymentId);

    Page<LedgerEntry> findByWalletIdOrderByCreatedAtDesc(Long walletId, Pageable pageable);
}
