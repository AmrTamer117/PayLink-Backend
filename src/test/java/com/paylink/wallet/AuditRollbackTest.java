package com.paylink.wallet;

import com.paylink.common.model.PreferredLanguage;
import com.paylink.common.service.AuditService;
import com.paylink.common.service.ConfigurationService;
import com.paylink.wallet.dto.CardTopUpRequest;
import com.paylink.wallet.dto.TopUpResponse;
import com.paylink.wallet.dto.WalletBalanceDto;
import com.paylink.wallet.model.Customer;
import com.paylink.wallet.service.WalletService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true"
})
class AuditRollbackTest {

    private static final String DEMO_CARD_NUMBER = "4111111111111111";
    private static final String DEMO_BCRYPT_HASH =
            "$2a$10$sHIeP.ArZBwvJvDmFIviBONf7Vz5y2GFvIg4hdBeJCCb3.rIy3HLC";

    @Autowired
    private WalletService walletService;

    @Autowired
    private ConfigurationService configurationService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoSpyBean
    private AuditService auditService;

    @BeforeEach
    void resetAuditSpyBefore() {
        Mockito.reset(auditSpyTarget());
    }

    @AfterEach
    void resetAuditSpyAfter() {
        Mockito.reset(auditSpyTarget());
    }

    @Test
    void holdFunds_WhenAuditThrows_RollsBackLedgerEntriesAtomically() {
        Customer customer = createFreshCustomer("Audit Hold Rollback");
        BigDecimal fundingAmount = resolveValidTopUpAmount();
        BigDecimal holdAmount = fundingAmount.divide(BigDecimal.valueOf(2), 2, RoundingMode.HALF_UP);

        TopUpResponse funded = walletService.topUpByCard(
                customer.getId(),
                new CardTopUpRequest(fundingAmount, DEMO_CARD_NUMBER, false)
        );
        Long walletId = funded.walletId();

        assertThat(funded.availableBalance()).isEqualByComparingTo(fundingAmount);
        assertThat(funded.heldBalance()).isEqualByComparingTo(BigDecimal.ZERO);

        List<Long> ledgerIdsBefore = queryCommittedLedgerIds(walletId);
        assertThat(ledgerIdsBefore).hasSize(1);

        doThrow(new RuntimeException("Simulated audit failure during holdFunds"))
                .when(auditSpyTarget())
                .record(any(), any(), any(), any(), any(), any(), any());

        assertThatThrownBy(() -> walletService.holdFunds(
                walletId,
                null,
                customer.getId(),
                holdAmount,
                "Audit rollback verification hold"
        ))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("Simulated audit failure during holdFunds");

        List<Long> ledgerIdsAfter = queryCommittedLedgerIds(walletId);
        assertThat(ledgerIdsAfter)
                .as("No orphan ledger_entry rows may be committed when AuditService throws during holdFunds")
                .containsExactlyElementsOf(ledgerIdsBefore);
        assertThat(ledgerIdsAfter.size() - ledgerIdsBefore.size()).isZero();

        WalletBalanceDto balanceAfter = walletService.getBalance(walletId);
        assertThat(balanceAfter.availableBalance()).isEqualByComparingTo(fundingAmount);
        assertThat(balanceAfter.heldBalance()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void topUpByCard_WhenAuditThrows_RollsBackLedgerEntryAtomically() {
        Customer customer = createFreshCustomer("Audit TopUp Rollback");
        BigDecimal topUpAmount = resolveValidTopUpAmount();
        Long walletId = walletService.getBalanceByUserId(customer.getId()).walletId();

        WalletBalanceDto balanceBefore = walletService.getBalance(walletId);
        assertThat(balanceBefore.availableBalance()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(balanceBefore.heldBalance()).isEqualByComparingTo(BigDecimal.ZERO);

        List<Long> ledgerIdsBefore = queryCommittedLedgerIds(walletId);
        assertThat(ledgerIdsBefore).isEmpty();

        doThrow(new RuntimeException("Simulated audit failure during topUpByCard"))
                .when(auditSpyTarget())
                .record(any(), any(), any(), any(), any(), any(), any());

        assertThatThrownBy(() -> walletService.topUpByCard(
                customer.getId(),
                new CardTopUpRequest(topUpAmount, DEMO_CARD_NUMBER, false)
        ))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("Simulated audit failure during topUpByCard");

        List<Long> ledgerIdsAfter = queryCommittedLedgerIds(walletId);
        assertThat(ledgerIdsAfter)
                .as("No orphan ledger_entry rows may be committed when AuditService throws during topUpByCard")
                .containsExactlyElementsOf(ledgerIdsBefore)
                .isEmpty();

        WalletBalanceDto balanceAfter = walletService.getBalance(walletId);
        assertThat(balanceAfter.availableBalance()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(balanceAfter.heldBalance()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    private Customer createFreshCustomer(String fullName) {
        int suffix = ThreadLocalRandom.current().nextInt(10000000, 90000000);
        String phone = "011" + suffix;
        String email = "audit_rollback_" + suffix + "@paylink.test";
        return walletService.createCustomerAccount(
                fullName,
                phone,
                email,
                DEMO_BCRYPT_HASH,
                PreferredLanguage.EN
        );
    }

    private BigDecimal resolveValidTopUpAmount() {
        BigDecimal minAmount = configurationService
                .getDecimal(ConfigurationService.TOPUP_MIN_AMOUNT)
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal maxAmount = configurationService
                .getDecimal(ConfigurationService.TOPUP_MAX_AMOUNT)
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal candidate = minAmount.multiply(BigDecimal.valueOf(2)).setScale(2, RoundingMode.HALF_UP);
        return candidate.compareTo(maxAmount) <= 0 ? candidate : minAmount;
    }

    private List<Long> queryCommittedLedgerIds(Long walletId) {
        return jdbcTemplate.queryForList(
                "SELECT id FROM ledger_entry WHERE wallet_id = ? ORDER BY id ASC",
                Long.class,
                walletId
        );
    }

    private AuditService auditSpyTarget() {
        return AopTestUtils.getTargetObject(auditService);
    }
}
