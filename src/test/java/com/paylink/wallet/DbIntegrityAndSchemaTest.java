package com.paylink.wallet;

import com.paylink.common.model.PreferredLanguage;
import com.paylink.wallet.dto.CardTopUpRequest;
import com.paylink.wallet.dto.TopUpResponse;
import com.paylink.wallet.model.Customer;
import com.paylink.wallet.service.WalletService;
import jakarta.persistence.Column;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.persistence.metamodel.EntityType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true"
})
class DbIntegrityAndSchemaTest {

    private static final String APP_SCHEMA = "public";
    private static final String DEMO_CARD_NUMBER = "4111111111111111";
    private static final TableColumn NON_MONETARY_RATE_COLUMN = new TableColumn("fee_rule", "percentage_rate");

    @Autowired
    private WalletService walletService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Test
    void immutabilityTriggers_RejectRawUpdateAndDeleteOnLedgerEntryAndAuditLog() {
        int suffix = ThreadLocalRandom.current().nextInt(10000000, 90000000);
        String phone = "012" + suffix;
        String email = "db_integrity_" + suffix + "@paylink.test";

        // Create committed target rows via the real public WalletService API (writes ledger_entry + audit_log).
        Customer customer = walletService.createCustomerAccount(
                "DB Integrity User",
                phone,
                email,
                "$2a$10$sHIeP.ArZBwvJvDmFIviBONf7Vz5y2GFvIg4hdBeJCCb3.rIy3HLC",
                PreferredLanguage.EN
        );
        TopUpResponse topUp = walletService.topUpByCard(
                customer.getId(),
                new CardTopUpRequest(new BigDecimal("100.00"), DEMO_CARD_NUMBER, false)
        );

        Long ledgerEntryId = topUp.entryId();
        assertThat(ledgerEntryId).isNotNull();

        Map<String, Object> originalLedger = jdbcTemplate.queryForMap(
                "SELECT id, amount, reason FROM ledger_entry WHERE id = ?",
                ledgerEntryId
        );
        BigDecimal originalLedgerAmount = (BigDecimal) originalLedger.get("amount");
        String originalLedgerReason = (String) originalLedger.get("reason");
        assertThat(originalLedgerAmount).isEqualByComparingTo("100.00");

        Long auditLogId = jdbcTemplate.queryForObject(
                "SELECT id FROM audit_log WHERE entity_type = 'WALLET' AND entity_id = ? "
                        + "ORDER BY id DESC LIMIT 1",
                Long.class,
                topUp.walletId()
        );
        assertThat(auditLogId).isNotNull();

        String originalAuditReason = jdbcTemplate.queryForObject(
                "SELECT reason FROM audit_log WHERE id = ?",
                String.class,
                auditLogId
        );
        assertThat(originalAuditReason).isNotBlank();

        // 1. UPDATE ledger_entry -> rejected with LEDGER_IMMUTABLE
        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE ledger_entry SET amount = ? WHERE id = ?",
                new BigDecimal("999.99"),
                ledgerEntryId
        ))
                .as("Raw UPDATE on ledger_entry must be rejected by trg_ledger_entry_immutable")
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("LEDGER_IMMUTABLE");

        assertLedgerRowUnchanged(ledgerEntryId, originalLedgerAmount, originalLedgerReason);

        // 2. DELETE ledger_entry -> rejected with LEDGER_IMMUTABLE
        assertThatThrownBy(() -> jdbcTemplate.update(
                "DELETE FROM ledger_entry WHERE id = ?",
                ledgerEntryId
        ))
                .as("Raw DELETE on ledger_entry must be rejected by trg_ledger_entry_immutable")
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("LEDGER_IMMUTABLE");

        assertLedgerRowUnchanged(ledgerEntryId, originalLedgerAmount, originalLedgerReason);

        // 3. UPDATE audit_log -> rejected with AUDIT_LOG_IMMUTABLE
        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE audit_log SET reason = ? WHERE id = ?",
                "Tampered audit log reason",
                auditLogId
        ))
                .as("Raw UPDATE on audit_log must be rejected by trg_audit_log_immutable")
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("AUDIT_LOG_IMMUTABLE");

        assertAuditRowUnchanged(auditLogId, originalAuditReason);

        // 4. DELETE audit_log -> rejected with AUDIT_LOG_IMMUTABLE
        assertThatThrownBy(() -> jdbcTemplate.update(
                "DELETE FROM audit_log WHERE id = ?",
                auditLogId
        ))
                .as("Raw DELETE on audit_log must be rejected by trg_audit_log_immutable")
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("AUDIT_LOG_IMMUTABLE");

        assertAuditRowUnchanged(auditLogId, originalAuditReason);
    }

    @Test
    void nfr02SchemaCheck_ZeroFloatingPointColumnsInApplicationSchema() {
        List<Map<String, Object>> floatingPointColumns = jdbcTemplate.queryForList(
                "SELECT table_name, column_name, data_type, udt_name "
                        + "FROM information_schema.columns "
                        + "WHERE table_schema = ? "
                        + "AND (data_type IN ('real', 'double precision', 'float') "
                        + "OR udt_name IN ('float4', 'float8'))",
                APP_SCHEMA
        );

        assertThat(floatingPointColumns)
                .as("NFR-02 forbids any floating-point columns in schema '%s'", APP_SCHEMA)
                .isEmpty();
    }

    @Test
    void nfr02SchemaCheck_AllEntityMonetaryBigDecimalColumnsUseNumeric19Scale2() {
        Set<TableColumn> monetaryColumns = discoverMonetaryBigDecimalColumns();
        assertThat(monetaryColumns)
                .as("Discovered JPA @Entity BigDecimal monetary columns must not be empty")
                .isNotEmpty()
                .hasSize(16);

        for (TableColumn column : monetaryColumns) {
            Map<String, Object> schemaCol = jdbcTemplate.queryForMap(
                    "SELECT data_type, numeric_precision, numeric_scale "
                            + "FROM information_schema.columns "
                            + "WHERE table_schema = ? AND table_name = ? AND column_name = ?",
                    APP_SCHEMA,
                    column.tableName(),
                    column.columnName()
            );

            assertThat(schemaCol.get("data_type"))
                    .as("%s.%s must have SQL data_type 'numeric'", column.tableName(), column.columnName())
                    .isEqualTo("numeric");
            assertThat(((Number) schemaCol.get("numeric_precision")).intValue())
                    .as("%s.%s must have numeric_precision 19", column.tableName(), column.columnName())
                    .isEqualTo(19);
            assertThat(((Number) schemaCol.get("numeric_scale")).intValue())
                    .as("%s.%s must have numeric_scale 2", column.tableName(), column.columnName())
                    .isEqualTo(2);
        }

        // Also assert the single non-monetary BigDecimal percentage rate column is exact numeric(10,4)
        Map<String, Object> rateCol = jdbcTemplate.queryForMap(
                "SELECT data_type, numeric_precision, numeric_scale "
                        + "FROM information_schema.columns "
                        + "WHERE table_schema = ? AND table_name = ? AND column_name = ?",
                APP_SCHEMA,
                NON_MONETARY_RATE_COLUMN.tableName(),
                NON_MONETARY_RATE_COLUMN.columnName()
        );
        assertThat(rateCol.get("data_type")).isEqualTo("numeric");
        assertThat(((Number) rateCol.get("numeric_precision")).intValue()).isEqualTo(10);
        assertThat(((Number) rateCol.get("numeric_scale")).intValue()).isEqualTo(4);
    }

    private Set<TableColumn> discoverMonetaryBigDecimalColumns() {
        Set<TableColumn> columns = new LinkedHashSet<>();
        for (EntityType<?> entityType : entityManagerFactory.getMetamodel().getEntities()) {
            Class<?> javaType = entityType.getJavaType();
            String tableName = resolveTableName(javaType);
            if (tableName == null) {
                continue;
            }
            for (Field field : javaType.getDeclaredFields()) {
                if (field.getType() != BigDecimal.class || field.isAnnotationPresent(Transient.class)) {
                    continue;
                }
                Column colAnn = field.getAnnotation(Column.class);
                String columnName = (colAnn != null && !colAnn.name().isBlank())
                        ? colAnn.name()
                        : field.getName();
                TableColumn tc = new TableColumn(tableName, columnName);
                if (!tc.equals(NON_MONETARY_RATE_COLUMN)) {
                    columns.add(tc);
                }
            }
        }
        return columns;
    }

    private String resolveTableName(Class<?> entityClass) {
        Class<?> current = entityClass;
        while (current != null && current != Object.class) {
            Table tableAnn = current.getAnnotation(Table.class);
            if (tableAnn != null && !tableAnn.name().isBlank()) {
                return tableAnn.name();
            }
            current = current.getSuperclass();
        }
        return null;
    }

    private void assertLedgerRowUnchanged(Long id, BigDecimal expectedAmount, String expectedReason) {
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT amount, reason FROM ledger_entry WHERE id = ?",
                id
        );
        assertThat((BigDecimal) row.get("amount")).isEqualByComparingTo(expectedAmount);
        assertThat(row.get("reason")).isEqualTo(expectedReason);
    }

    private void assertAuditRowUnchanged(Long id, String expectedReason) {
        String reason = jdbcTemplate.queryForObject(
                "SELECT reason FROM audit_log WHERE id = ?",
                String.class,
                id
        );
        assertThat(reason).isEqualTo(expectedReason);
    }

    private record TableColumn(String tableName, String columnName) {
    }
}
