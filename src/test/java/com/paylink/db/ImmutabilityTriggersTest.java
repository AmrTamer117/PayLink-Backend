package com.paylink.db;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true"
})
class ImmutabilityTriggersTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void ledgerEntryRejectsUpdateAndDeleteWhileAllowingInsertAndSelect() {
        runInRollbackTransaction(() -> {
            Long userId = insertTestCustomer("01099887766", "ledger_immutability@paylink.test");
            Long walletId = insertTestWallet(userId);

            Long ledgerEntryId = jdbcTemplate.queryForObject(
                    "INSERT INTO ledger_entry (wallet_id, performed_by_user_id, entry_type, "
                            + "balance_type, amount, reason, created_at) "
                            + "VALUES (?, ?, 'TOP_UP', 'AVAILABLE', ?, 'Initial top-up', NOW()) RETURNING id",
                    Long.class,
                    walletId,
                    userId,
                    new BigDecimal("150.00")
            );
            assertThat(ledgerEntryId).isNotNull();

            BigDecimal insertedAmount = jdbcTemplate.queryForObject(
                    "SELECT amount FROM ledger_entry WHERE id = ?",
                    BigDecimal.class,
                    ledgerEntryId
            );
            assertThat(insertedAmount).isEqualByComparingTo("150.00");

            assertThatThrownBy(() -> runInsideSavepoint("sp_ledger_update", () -> jdbcTemplate.update(
                    "UPDATE ledger_entry SET amount = ? WHERE id = ?",
                    new BigDecimal("999.99"),
                    ledgerEntryId
            )))
                    .as("UPDATE on ledger_entry must be rejected by immutability trigger")
                    .isInstanceOf(DataAccessException.class)
                    .hasMessageContaining("LEDGER_IMMUTABLE");

            assertThatThrownBy(() -> runInsideSavepoint("sp_ledger_delete", () -> jdbcTemplate.update(
                    "DELETE FROM ledger_entry WHERE id = ?",
                    ledgerEntryId
            )))
                    .as("DELETE on ledger_entry must be rejected by immutability trigger")
                    .isInstanceOf(DataAccessException.class)
                    .hasMessageContaining("LEDGER_IMMUTABLE");

            BigDecimal amountAfterBlockedMutations = jdbcTemplate.queryForObject(
                    "SELECT amount FROM ledger_entry WHERE id = ?",
                    BigDecimal.class,
                    ledgerEntryId
            );
            assertThat(amountAfterBlockedMutations).isEqualByComparingTo("150.00");
        });
    }

    @Test
    void auditLogRejectsUpdateAndDeleteWhileAllowingInsertAndSelect() {
        runInRollbackTransaction(() -> {
            Long userId = insertTestCustomer("01199887766", "audit_immutability@paylink.test");

            Long auditLogId = jdbcTemplate.queryForObject(
                    "INSERT INTO audit_log (user_id, action, entity_type, entity_id, "
                            + "new_value, reason, correlation_id, created_at) "
                            + "VALUES (?, 'USER_REGISTERED', 'APP_USER', ?, "
                            + "CAST('{\"status\":\"ACTIVE\"}' AS jsonb), "
                            + "'Initial audit entry', 'corr-immutability-test', NOW()) RETURNING id",
                    Long.class,
                    userId,
                    userId
            );
            assertThat(auditLogId).isNotNull();

            String originalReason = jdbcTemplate.queryForObject(
                    "SELECT reason FROM audit_log WHERE id = ?",
                    String.class,
                    auditLogId
            );
            assertThat(originalReason).isEqualTo("Initial audit entry");

            assertThatThrownBy(() -> runInsideSavepoint("sp_audit_update", () -> jdbcTemplate.update(
                    "UPDATE audit_log SET reason = ? WHERE id = ?",
                    "Tampered audit entry",
                    auditLogId
            )))
                    .as("UPDATE on audit_log must be rejected by immutability trigger")
                    .isInstanceOf(DataAccessException.class)
                    .hasMessageContaining("AUDIT_LOG_IMMUTABLE");

            assertThatThrownBy(() -> runInsideSavepoint("sp_audit_delete", () -> jdbcTemplate.update(
                    "DELETE FROM audit_log WHERE id = ?",
                    auditLogId
            )))
                    .as("DELETE on audit_log must be rejected by immutability trigger")
                    .isInstanceOf(DataAccessException.class)
                    .hasMessageContaining("AUDIT_LOG_IMMUTABLE");

            String reasonAfterBlockedMutations = jdbcTemplate.queryForObject(
                    "SELECT reason FROM audit_log WHERE id = ?",
                    String.class,
                    auditLogId
            );
            assertThat(reasonAfterBlockedMutations).isEqualTo("Initial audit entry");
        });
    }

    private Long insertTestCustomer(String phoneNumber, String email) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO app_user (role, full_name, phone_number, email, password_hash, "
                        + "preferred_language, status, is_manually_blocked, verification_level, created_at) "
                        + "VALUES ('CUSTOMER', 'Trigger Test User', ?, ?, 'hashed', "
                        + "'EN', 'ACTIVE', FALSE, 'BASIC', NOW()) RETURNING id",
                Long.class,
                phoneNumber,
                email
        );
    }

    private Long insertTestWallet(Long userId) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO wallet (user_id, wallet_type, currency, version, created_at) "
                        + "VALUES (?, 'CUSTOMER', 'EGP', 0, NOW()) RETURNING id",
                Long.class,
                userId
        );
    }

    private void runInRollbackTransaction(Runnable action) {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.executeWithoutResult(status -> {
            action.run();
            status.setRollbackOnly();
        });
    }

    private void runInsideSavepoint(String savepointName, Runnable action) {
        jdbcTemplate.execute("SAVEPOINT " + savepointName);
        try {
            action.run();
            jdbcTemplate.execute("RELEASE SAVEPOINT " + savepointName);
        } catch (RuntimeException ex) {
            jdbcTemplate.execute("ROLLBACK TO SAVEPOINT " + savepointName);
            jdbcTemplate.execute("RELEASE SAVEPOINT " + savepointName);
            throw ex;
        }
    }
}
