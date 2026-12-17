package com.paylink.integration;

import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.authentication.security.JwtTokenProvider;
import com.paylink.common.model.PreferredLanguage;
import com.paylink.integration.adapter.BillerAdapter;
import com.paylink.integration.factory.BillerAdapterFactory;
import com.paylink.integration.support.EmbeddedBillerMocks.GasCoMockServer;
import com.paylink.payment.controller.PaymentController;
import com.paylink.payment.dto.BillInquiryResponse;
import com.paylink.payment.dto.CreateInquiryRequest;
import com.paylink.payment.dto.CreatePaymentRequest;
import com.paylink.payment.dto.PaymentResponse;
import com.paylink.payment.model.PaymentStatus;
import com.paylink.wallet.dto.CardTopUpRequest;
import com.paylink.wallet.dto.TopUpResponse;
import com.paylink.wallet.model.Customer;
import com.paylink.wallet.service.WalletService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Hard Case #8 (NFR-06 Plug-and-Play New Biller): registers {@link GasCoAdapter} strictly from
 * the test source tree, inserts GASCO catalog/fee rows into PostgreSQL, and verifies the full
 * end-to-end payment flow (Inquiry -> Pay -> FundsHeld -> SentToBiller -> Completed -> Capture
 * -> Fee Income -> Notification) with ZERO production edits in wallet, payment, fee, notification,
 * or BillerAdapterFactory.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.jpa.hibernate.ddl-auto=validate",
                "spring.flyway.enabled=true"
        }
)
@Import(GasCoAdapter.class)
class HardCase8PlugAndPlayBillerTest {

    private static final String DEMO_CARD = "4111111111111111";
    private static final String DEMO_HASH =
            "$2a$10$sHIeP.ArZBwvJvDmFIviBONf7Vz5y2GFvIg4hdBeJCCb3.rIy3HLC";

    private static GasCoMockServer gasCoMock;

    @LocalServerPort
    private int port;

    @Autowired
    private BillerAdapterFactory billerAdapterFactory;

    @Autowired
    private WalletService walletService;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private HttpClient httpClient;
    private Long gasCoBillerId;
    private Long gasCoServiceId;
    private Long platformWalletId;

    @BeforeAll
    static void startGasCoMock() throws IOException {
        gasCoMock = new GasCoMockServer();
    }

    @AfterAll
    static void stopGasCoMock() {
        if (gasCoMock != null) {
            gasCoMock.close();
        }
    }

    @DynamicPropertySource
    static void registerGasCoUrl(DynamicPropertyRegistry registry) {
        registry.add("paylink.billers.gasco.base-url", () -> gasCoMock.baseUrl());
    }

    @BeforeEach
    void setUp() {
        httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        platformWalletId = jdbcTemplate.queryForObject(
                "SELECT id FROM wallet WHERE wallet_type = 'PLATFORM'", Long.class
        );
        seedGasCoCatalogIfMissing();
    }

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    void hardCase8_PlugAndPlayGasCoAdapter_FullEndToEndPaymentSucceedsWithZeroCoreChanges() throws Exception {
        // 1. Verify BillerAdapterFactory auto-discovered GasCoAdapter bean with zero factory edits
        BillerAdapter resolved = billerAdapterFactory.getAdapter(GasCoAdapter.BILLER_CODE);
        assertThat(resolved).isInstanceOf(GasCoAdapter.class);
        assertThat(billerAdapterFactory.registeredBillerCodes())
                .contains("ELECTROCO", "AQUACO", "TOPUPNET", "GASCO");

        // 2. Create & fund customer
        int rand = ThreadLocalRandom.current().nextInt(10000000, 99999999);
        Customer customer = walletService.createCustomerAccount(
                "HardCase8 Gas User",
                "011" + rand,
                "hc8_" + rand + "@paylink.test",
                DEMO_HASH,
                PreferredLanguage.EN
        );
        TopUpResponse funded = walletService.topUpByCard(
                customer.getId(), new CardTopUpRequest(new BigDecimal("300.00"), DEMO_CARD, false)
        );
        String token = jwtTokenProvider.generateAccessToken(new CustomUserDetails(customer));
        BigDecimal platformBefore = queryWalletBucketSum(platformWalletId, "AVAILABLE");

        // 3. Real Bill Inquiry -> GasCoMockServer (120.00 bill + 3.00 fixed fee = 123.00 total)
        CreateInquiryRequest inquiryReq = new CreateInquiryRequest(
                gasCoBillerId, gasCoServiceId, Map.of("contractNumber", "GAS-998877"), null
        );
        HttpResponse<String> inqHttp = httpClient.send(
                HttpRequest.newBuilder()
                        .uri(URI.create("http://localhost:" + port + "/api/v1/inquiries"))
                        .header("Authorization", "Bearer " + token)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(
                                objectMapper.writeValueAsString(inquiryReq), StandardCharsets.UTF_8))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertThat(inqHttp.statusCode()).isEqualTo(HttpStatus.CREATED.value());
        BillInquiryResponse inquiry = objectMapper.readValue(inqHttp.body(), BillInquiryResponse.class);
        assertThat(inquiry.billerCode()).isEqualTo("GASCO");
        assertThat(inquiry.billAmount()).isEqualByComparingTo("120.00");
        assertThat(inquiry.serviceFee()).isEqualByComparingTo("3.00");
        assertThat(inquiry.totalAmount()).isEqualByComparingTo("123.00");

        // 4. Real Bill Payment -> GasCoMockServer
        CreatePaymentRequest payReq = new CreatePaymentRequest(inquiry.inquiryId(), inquiry.billAmount());
        HttpResponse<String> payHttp = httpClient.send(
                HttpRequest.newBuilder()
                        .uri(URI.create("http://localhost:" + port + "/api/v1/payments"))
                        .header("Authorization", "Bearer " + token)
                        .header(PaymentController.IDEMPOTENCY_KEY_HEADER, "hc8-gas-" + rand)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(
                                objectMapper.writeValueAsString(payReq), StandardCharsets.UTF_8))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertThat(payHttp.statusCode()).isEqualTo(HttpStatus.CREATED.value());
        PaymentResponse payment = objectMapper.readValue(payHttp.body(), PaymentResponse.class);
        assertThat(payment.state()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(payment.billerReference()).startsWith("GAS-");
        assertThat(gasCoMock.payRequestCount()).isGreaterThanOrEqualTo(1);

        // 5. Verify PaymentTransition path: INITIATED -> FUNDS_HELD -> SENT_TO_BILLER -> COMPLETED
        List<Map<String, Object>> transitions = jdbcTemplate.queryForList(
                "SELECT from_state, to_state FROM payment_transition WHERE payment_id = ? "
                        + "ORDER BY transitioned_at ASC, id ASC",
                payment.paymentId()
        );
        assertThat(transitions).hasSize(3);
        assertThat(transitions.get(0).get("to_state")).isEqualTo("FUNDS_HELD");
        assertThat(transitions.get(1).get("to_state")).isEqualTo("SENT_TO_BILLER");
        assertThat(transitions.get(2).get("to_state")).isEqualTo("COMPLETED");

        // 6. Verify Wallet capture + PLATFORM fee income (exact BigDecimal)
        assertThat(queryWalletBucketSum(funded.walletId(), "AVAILABLE")).isEqualByComparingTo("177.00");
        assertThat(queryWalletBucketSum(funded.walletId(), "HELD")).isEqualByComparingTo("0.00");
        assertThat(queryWalletBucketSum(platformWalletId, "AVAILABLE").subtract(platformBefore))
                .isEqualByComparingTo("3.00");

        // 7. Verify SMS + Push PAYMENT_COMPLETED notifications
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            List<Map<String, Object>> notifications = jdbcTemplate.queryForList(
                    "SELECT channel, message FROM notification "
                            + "WHERE user_id = ? AND message_type = 'PAYMENT_COMPLETED'",
                    customer.getId()
            );
            assertThat(notifications).extracting(n -> n.get("channel").toString())
                    .containsExactlyInAnyOrder("SMS", "PUSH");
            for (Map<String, Object> n : notifications) {
                assertThat(n.get("message").toString()).contains("GasCo").contains(payment.reference());
            }
        });
    }

    private void seedGasCoCatalogIfMissing() {
        List<Long> existing = jdbcTemplate.queryForList(
                "SELECT id FROM biller WHERE code = 'GASCO'", Long.class
        );
        if (!existing.isEmpty()) {
            gasCoBillerId = existing.getFirst();
            gasCoServiceId = jdbcTemplate.queryForObject(
                    "SELECT id FROM service WHERE biller_id = ? ORDER BY id ASC LIMIT 1",
                    Long.class,
                    gasCoBillerId
            );
            return;
        }

        gasCoBillerId = jdbcTemplate.queryForObject(
                "INSERT INTO biller (code, name, category, integration_type, timeout_seconds, status, created_at) "
                        + "VALUES ('GASCO', 'GasCo', 'GAS', 'SYNC', 10, 'ACTIVE', CURRENT_TIMESTAMP) RETURNING id",
                Long.class
        );
        gasCoServiceId = jdbcTemplate.queryForObject(
                "INSERT INTO service (biller_id, name, min_amount, max_amount, status, created_at) "
                        + "VALUES (?, 'Gas Bill Payment', 5.00, 10000.00, 'ACTIVE', CURRENT_TIMESTAMP) RETURNING id",
                Long.class,
                gasCoBillerId
        );
        jdbcTemplate.update(
                "INSERT INTO input_field (service_id, field_name, display_name, data_type, is_required, "
                        + "validation_rule, display_order) "
                        + "VALUES (?, 'contractNumber', 'Contract Number', 'STRING', TRUE, '^[A-Za-z0-9-]{6,20}$', 1)",
                gasCoServiceId
        );
        jdbcTemplate.update(
                "INSERT INTO fee_rule (service_id, fee_type, fixed_amount, effective_from, status) "
                        + "VALUES (?, 'FIXED', 3.00, '2026-01-01T00:00:00Z', 'ACTIVE')",
                gasCoServiceId
        );
    }

    private BigDecimal queryWalletBucketSum(Long walletId, String bucket) {
        return jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(amount), 0.00) FROM ledger_entry WHERE wallet_id = ? AND balance_type = ?",
                BigDecimal.class,
                walletId,
                bucket
        );
    }
}
