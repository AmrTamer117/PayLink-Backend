package com.paylink.db;

import com.paylink.common.service.ConfigurationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true"
})
class SeedDataValidationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private ConfigurationService configurationService;

    @Test
    void platformWalletIsSeededExactlyOnce() {
        List<Map<String, Object>> platformWallets = jdbcTemplate.queryForList(
                "SELECT id, user_id, wallet_type, currency, version "
                        + "FROM wallet WHERE wallet_type = 'PLATFORM'"
        );

        assertThat(platformWallets).hasSize(1);
        Map<String, Object> platformWallet = platformWallets.get(0);
        assertThat(platformWallet.get("user_id")).isNull();
        assertThat(platformWallet.get("wallet_type")).isEqualTo("PLATFORM");
        assertThat(platformWallet.get("currency")).isEqualTo("EGP");
        assertThat(((Number) platformWallet.get("version")).longValue()).isEqualTo(0L);
    }

    @Test
    void allElevenSection26ConfigurationRowsExistWithExactValues() {
        Map<String, String> expectedConfigs = new LinkedHashMap<>();
        expectedConfigs.put(ConfigurationService.DAILY_LIMIT_BASIC, "5000.00");
        expectedConfigs.put(ConfigurationService.DAILY_LIMIT_VERIFIED, "30000.00");
        expectedConfigs.put(ConfigurationService.SINGLE_PAYMENT_MIN, "5.00");
        expectedConfigs.put(ConfigurationService.SINGLE_PAYMENT_MAX, "10000.00");
        expectedConfigs.put(ConfigurationService.TOPUP_MIN_AMOUNT, "10.00");
        expectedConfigs.put(ConfigurationService.TOPUP_MAX_AMOUNT, "10000.00");
        expectedConfigs.put(ConfigurationService.BILLER_TIMEOUT_SECONDS, "10");
        expectedConfigs.put(ConfigurationService.UNKNOWN_RETRY_MINUTES, "1,5,15");
        expectedConfigs.put(ConfigurationService.NOTIFICATION_MAX_RETRIES, "3");
        expectedConfigs.put(ConfigurationService.NOTIFICATION_RETRY_SECONDS, "30,120,600");
        expectedConfigs.put(ConfigurationService.INQUIRY_TTL_MINUTES, "5");

        for (Map.Entry<String, String> entry : expectedConfigs.entrySet()) {
            List<String> values = jdbcTemplate.queryForList(
                    "SELECT value FROM configuration WHERE config_key = ?",
                    String.class,
                    entry.getKey()
            );
            assertThat(values)
                    .as("Configuration key %s should exist with exact value", entry.getKey())
                    .containsExactly(entry.getValue());
        }

        assertThat(configurationService.getDecimal(ConfigurationService.DAILY_LIMIT_BASIC))
                .isEqualByComparingTo("5000.00");
        assertThat(configurationService.getDecimal(ConfigurationService.DAILY_LIMIT_VERIFIED))
                .isEqualByComparingTo("30000.00");
        assertThat(configurationService.getDecimal(ConfigurationService.SINGLE_PAYMENT_MIN))
                .isEqualByComparingTo("5.00");
        assertThat(configurationService.getDecimal(ConfigurationService.SINGLE_PAYMENT_MAX))
                .isEqualByComparingTo("10000.00");
        assertThat(configurationService.getDecimal(ConfigurationService.TOPUP_MIN_AMOUNT))
                .isEqualByComparingTo("10.00");
        assertThat(configurationService.getDecimal(ConfigurationService.TOPUP_MAX_AMOUNT))
                .isEqualByComparingTo("10000.00");
        assertThat(configurationService.getInt(ConfigurationService.BILLER_TIMEOUT_SECONDS)).isEqualTo(10);
        assertThat(configurationService.getIntList(ConfigurationService.UNKNOWN_RETRY_MINUTES))
                .containsExactly(1, 5, 15);
        assertThat(configurationService.getInt(ConfigurationService.NOTIFICATION_MAX_RETRIES)).isEqualTo(3);
        assertThat(configurationService.getIntList(ConfigurationService.NOTIFICATION_RETRY_SECONDS))
                .containsExactly(30, 120, 600);
        assertThat(configurationService.getInt(ConfigurationService.INQUIRY_TTL_MINUTES)).isEqualTo(5);
    }

    @Test
    void defaultDemoAccountsAndAgentWalletAreSeededWithValidBcryptHashes() {
        assertDemoAccount("ADMIN", "admin@paylink.eg", "01000000001", "Admin@PayLink2026!");
        assertDemoAccount("SUPPORT", "support@paylink.eg", "01000000002", "Support@PayLink2026!");
        Long agentUserId = assertDemoAccount("AGENT", "agent@paylink.eg", "01000000003", "Agent@PayLink2026!");

        Map<String, Object> agentDetails = jdbcTemplate.queryForMap(
                "SELECT shop_name, terminal_id FROM app_user WHERE id = ?",
                agentUserId
        );
        assertThat((String) agentDetails.get("shop_name")).isNotBlank();
        assertThat((String) agentDetails.get("terminal_id")).isNotBlank();

        List<Map<String, Object>> agentWallets = jdbcTemplate.queryForList(
                "SELECT wallet_type, currency, version FROM wallet WHERE user_id = ?",
                agentUserId
        );
        assertThat(agentWallets).hasSize(1);
        assertThat(agentWallets.get(0).get("wallet_type")).isEqualTo("AGENT");
        assertThat(agentWallets.get(0).get("currency")).isEqualTo("EGP");
        assertThat(((Number) agentWallets.get(0).get("version")).longValue()).isEqualTo(0L);
    }

    @Test
    void mandatoryBillersAndOptionalInternetServiceSeededWithInputFieldsAndFeeRules() {
        Map<String, Object> electroFee = assertBillerWithServiceAndInput(
                "ELECTROCO", "SYNC", "meterNumber"
        );
        assertThat(electroFee.get("fee_type")).isEqualTo("FIXED");
        assertThat((BigDecimal) electroFee.get("fixed_amount")).isEqualByComparingTo("2.50");

        Map<String, Object> aquaFee = assertBillerWithServiceAndInput(
                "AQUACO", "SYNC", "subscriberNumber"
        );
        assertThat(aquaFee.get("fee_type")).isEqualTo("FIXED");
        assertThat((BigDecimal) aquaFee.get("fixed_amount")).isEqualByComparingTo("2.50");

        Map<String, Object> topupFee = assertBillerWithServiceAndInput(
                "TOPUPNET", "ASYNC_CALLBACK", "mobileNumber"
        );
        assertThat(topupFee.get("fee_type")).isEqualTo("PERCENTAGE");
        assertThat((BigDecimal) topupFee.get("percentage_rate")).isEqualByComparingTo("0.0150");
        assertThat((BigDecimal) topupFee.get("min_fee")).isEqualByComparingTo("1.00");

        Map<String, Object> internetFee = assertBillerWithServiceAndInput(
                "NETCO", "BATCH", "accountNumber"
        );
        assertThat(internetFee.get("fee_type")).isEqualTo("TIERED");
        assertThat((BigDecimal) internetFee.get("fixed_amount")).isEqualByComparingTo("2.00");
        assertThat((BigDecimal) internetFee.get("tier_threshold")).isEqualByComparingTo("200.00");
        assertThat((BigDecimal) internetFee.get("fee_above_threshold")).isEqualByComparingTo("4.00");
    }

    private Long assertDemoAccount(String expectedRole, String email, String expectedPhone, String rawPassword) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, role, phone_number, password_hash, status FROM app_user WHERE email = ?",
                email
        );
        assertThat(rows).as("Demo account %s should exist", email).hasSize(1);

        Map<String, Object> user = rows.get(0);
        assertThat(user.get("role")).isEqualTo(expectedRole);
        assertThat(user.get("phone_number")).isEqualTo(expectedPhone);
        assertThat(user.get("status")).isEqualTo("ACTIVE");

        String passwordHash = (String) user.get("password_hash");
        assertThat(passwordHash)
                .as("Password hash for %s must be valid BCrypt ($2a$/$2b$)", email)
                .matches("^\\$2[ab]\\$.*");
        assertThat(passwordEncoder.matches(rawPassword, passwordHash))
                .as("PasswordEncoder must match documented demo password for %s", email)
                .isTrue();

        return ((Number) user.get("id")).longValue();
    }

    private Map<String, Object> assertBillerWithServiceAndInput(
            String billerCode,
            String expectedIntegrationType,
            String expectedInputFieldName
    ) {
        List<Map<String, Object>> billers = jdbcTemplate.queryForList(
                "SELECT id, integration_type, status FROM biller WHERE code = ?",
                billerCode
        );
        assertThat(billers).as("Biller %s should exist", billerCode).hasSize(1);
        assertThat(billers.get(0).get("integration_type")).isEqualTo(expectedIntegrationType);
        assertThat(billers.get(0).get("status")).isEqualTo("ACTIVE");
        Long billerId = ((Number) billers.get(0).get("id")).longValue();

        List<Map<String, Object>> services = jdbcTemplate.queryForList(
                "SELECT id, status FROM service WHERE biller_id = ?",
                billerId
        );
        assertThat(services).as("Service for biller %s should exist", billerCode).hasSize(1);
        assertThat(services.get(0).get("status")).isEqualTo("ACTIVE");
        Long serviceId = ((Number) services.get(0).get("id")).longValue();

        List<Map<String, Object>> fields = jdbcTemplate.queryForList(
                "SELECT field_name, is_required FROM input_field WHERE service_id = ? AND field_name = ?",
                serviceId,
                expectedInputFieldName
        );
        assertThat(fields)
                .as("Required input field %s for biller %s should exist", expectedInputFieldName, billerCode)
                .hasSize(1);
        assertThat(fields.get(0).get("is_required")).isEqualTo(Boolean.TRUE);

        List<Map<String, Object>> feeRules = jdbcTemplate.queryForList(
                "SELECT fee_type, fixed_amount, percentage_rate, min_fee, tier_threshold, fee_above_threshold, status "
                        + "FROM fee_rule WHERE service_id = ? AND status = 'ACTIVE'",
                serviceId
        );
        assertThat(feeRules).as("Active fee rule for biller %s should exist", billerCode).hasSize(1);
        return feeRules.get(0);
    }
}
