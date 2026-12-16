package com.paylink.db;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true"
})
class FlywaySchemaValidationTest {

    private static final List<String> EXPECTED_TABLES = List.of(
            "app_user",
            "wallet",
            "ledger_entry",
            "biller",
            "service",
            "input_field",
            "fee_rule",
            "promotion",
            "bill_inquiry",
            "idempotency_record",
            "payment",
            "payment_transition",
            "biller_callback",
            "refund_request",
            "notification",
            "audit_log",
            "settlement_file",
            "reconciliation_report",
            "reconciliation_item",
            "configuration"
    );

    private static final List<String[]> EXPECTED_MONETARY_COLUMNS = List.of(
            new String[]{"ledger_entry", "amount"},
            new String[]{"service", "min_amount"},
            new String[]{"service", "max_amount"},
            new String[]{"fee_rule", "fixed_amount"},
            new String[]{"fee_rule", "min_fee"},
            new String[]{"fee_rule", "tier_threshold"},
            new String[]{"fee_rule", "fee_above_threshold"},
            new String[]{"bill_inquiry", "bill_amount"},
            new String[]{"bill_inquiry", "service_fee"},
            new String[]{"bill_inquiry", "total_amount"},
            new String[]{"payment", "bill_amount"},
            new String[]{"payment", "service_fee"},
            new String[]{"payment", "total_amount"},
            new String[]{"refund_request", "refund_amount"},
            new String[]{"reconciliation_item", "internal_amount"},
            new String[]{"reconciliation_item", "biller_amount"}
    );

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void allTwentyEntityTablesExistAndFlywayV1Applied() {
        Integer appliedV1Count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE version = '1' AND success = TRUE",
                Integer.class
        );
        assertThat(appliedV1Count).isEqualTo(1);

        List<String> actualTables = jdbcTemplate.queryForList(
                "SELECT table_name FROM information_schema.tables "
                        + "WHERE table_schema = 'public' AND table_type = 'BASE TABLE'",
                String.class
        );

        assertThat(actualTables).containsAll(EXPECTED_TABLES);
    }

    @Test
    void noFloatingPointColumnsAndAllMonetaryColumnsUseNumeric19Scale2() {
        List<Map<String, Object>> floatColumns = jdbcTemplate.queryForList(
                "SELECT table_name, column_name, data_type, udt_name "
                        + "FROM information_schema.columns "
                        + "WHERE table_schema = 'public' "
                        + "AND table_name <> 'flyway_schema_history' "
                        + "AND (data_type IN ('real', 'double precision') "
                        + "OR udt_name IN ('float4', 'float8'))"
        );
        assertThat(floatColumns)
                .as("No monetary or domain column may use floating-point SQL types (NFR-02)")
                .isEmpty();

        for (String[] tableCol : EXPECTED_MONETARY_COLUMNS) {
            String tableName = tableCol[0];
            String columnName = tableCol[1];

            Map<String, Object> colInfo = jdbcTemplate.queryForMap(
                    "SELECT data_type, numeric_precision, numeric_scale "
                            + "FROM information_schema.columns "
                            + "WHERE table_schema = 'public' AND table_name = ? AND column_name = ?",
                    tableName,
                    columnName
            );

            assertThat(colInfo.get("data_type"))
                    .as("%s.%s data_type", tableName, columnName)
                    .isEqualTo("numeric");
            assertThat(((Number) colInfo.get("numeric_precision")).intValue())
                    .as("%s.%s numeric_precision", tableName, columnName)
                    .isEqualTo(19);
            assertThat(((Number) colInfo.get("numeric_scale")).intValue())
                    .as("%s.%s numeric_scale", tableName, columnName)
                    .isEqualTo(2);
        }

        Map<String, Object> rateInfo = jdbcTemplate.queryForMap(
                "SELECT data_type, numeric_precision, numeric_scale "
                        + "FROM information_schema.columns "
                        + "WHERE table_schema = 'public' AND table_name = 'fee_rule' "
                        + "AND column_name = 'percentage_rate'"
        );
        assertThat(rateInfo.get("data_type")).isEqualTo("numeric");
        assertThat(((Number) rateInfo.get("numeric_precision")).intValue()).isEqualTo(10);
        assertThat(((Number) rateInfo.get("numeric_scale")).intValue()).isEqualTo(4);
    }

    @Test
    void egyptianPhoneRegexConstraintAcceptsValidAndRejectsInvalidPhones() {
        List<String> validPhones = List.of("01012345678", "01112345678", "01212345678", "01512345678");
        for (int i = 0; i < validPhones.size(); i++) {
            String phone = validPhones.get(i);
            String email = "valid_phone_" + i + "@paylink.test";
            runInRollbackTransaction(() -> jdbcTemplate.update(
                    "INSERT INTO app_user (role, full_name, phone_number, email, password_hash, "
                            + "preferred_language, status, is_manually_blocked, verification_level, created_at) "
                            + "VALUES ('CUSTOMER', 'Valid User', ?, ?, 'hashed', 'EN', 'ACTIVE', FALSE, 'BASIC', NOW())",
                    phone,
                    email
            ));
        }

        List<String> invalidPhones = List.of("01312345678", "0101234567", "010123456789", "+201012345678", "02012345678");
        for (int i = 0; i < invalidPhones.size(); i++) {
            String badPhone = invalidPhones.get(i);
            String email = "invalid_phone_" + i + "@paylink.test";
            assertThatThrownBy(() -> runInNewTransaction(() -> jdbcTemplate.update(
                    "INSERT INTO app_user (role, full_name, phone_number, email, password_hash, "
                            + "preferred_language, status, is_manually_blocked, verification_level, created_at) "
                            + "VALUES ('CUSTOMER', 'Bad User', ?, ?, 'hashed', 'EN', 'ACTIVE', FALSE, 'BASIC', NOW())",
                    badPhone,
                    email
            )))
                    .as("Phone '%s' should violate Egyptian phone CHECK constraint", badPhone)
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
    }

    @Test
    void serviceMinAmountLessOrEqualMaxAmountConstraintEnforced() {
        Long billerId = jdbcTemplate.queryForObject(
                "INSERT INTO biller (code, name, category, integration_type, timeout_seconds, status, created_at) "
                        + "VALUES ('CHK_BILLER', 'Check Range Biller', 'UTILITY', 'SYNC', 10, 'ACTIVE', NOW()) "
                        + "RETURNING id",
                Long.class
        );
        try {
            runInRollbackTransaction(() -> {
                jdbcTemplate.update(
                        "INSERT INTO service (biller_id, name, min_amount, max_amount, status, created_at) "
                                + "VALUES (?, 'Valid Range', ?, ?, 'ACTIVE', NOW())",
                        billerId,
                        new BigDecimal("5.00"),
                        new BigDecimal("10000.00")
                );
                jdbcTemplate.update(
                        "INSERT INTO service (biller_id, name, min_amount, max_amount, status, created_at) "
                                + "VALUES (?, 'Equal Bounds', ?, ?, 'ACTIVE', NOW())",
                        billerId,
                        new BigDecimal("50.00"),
                        new BigDecimal("50.00")
                );
            });

            assertThatThrownBy(() -> runInNewTransaction(() -> jdbcTemplate.update(
                    "INSERT INTO service (biller_id, name, min_amount, max_amount, status, created_at) "
                            + "VALUES (?, 'Invalid Range', ?, ?, 'ACTIVE', NOW())",
                    billerId,
                    new BigDecimal("500.00"),
                    new BigDecimal("100.00")
            )))
                    .as("min_amount > max_amount must be rejected by CHECK constraint")
                    .isInstanceOf(DataIntegrityViolationException.class);
        } finally {
            jdbcTemplate.update("DELETE FROM biller WHERE id = ?", billerId);
        }
    }

    @Test
    void partialUniqueIndexUkWalletPlatformSingleEnforcesSinglePlatformWallet() {
        Integer indexExists = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pg_indexes "
                        + "WHERE schemaname = 'public' AND tablename = 'wallet' "
                        + "AND indexname = 'uk_wallet_platform_single'",
                Integer.class
        );
        assertThat(indexExists).isEqualTo(1);

        Long existingPlatformCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wallet WHERE wallet_type = 'PLATFORM'",
                Long.class
        );

        Long insertedPlatformWalletId = null;
        try {
            if (existingPlatformCount == 0L) {
                insertedPlatformWalletId = jdbcTemplate.queryForObject(
                        "INSERT INTO wallet (user_id, wallet_type, currency, version, created_at) "
                                + "VALUES (NULL, 'PLATFORM', 'EGP', 0, NOW()) RETURNING id",
                        Long.class
                );
            }

            assertThatThrownBy(() -> runInNewTransaction(() -> jdbcTemplate.update(
                    "INSERT INTO wallet (user_id, wallet_type, currency, version, created_at) "
                            + "VALUES (NULL, 'PLATFORM', 'EGP', 0, NOW())"
            )))
                    .as("A second PLATFORM wallet must be rejected by uk_wallet_platform_single")
                    .isInstanceOf(DataIntegrityViolationException.class);
        } finally {
            if (insertedPlatformWalletId != null) {
                jdbcTemplate.update("DELETE FROM wallet WHERE id = ?", insertedPlatformWalletId);
            }
        }
    }

    private void runInRollbackTransaction(Runnable action) {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.executeWithoutResult(status -> {
            action.run();
            status.setRollbackOnly();
        });
    }

    private void runInNewTransaction(Runnable action) {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.executeWithoutResult(status -> action.run());
    }
}
