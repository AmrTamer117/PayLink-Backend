package com.paylink.payment;

import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.authentication.security.JwtTokenProvider;
import com.paylink.common.model.BillerResult;
import com.paylink.common.model.PreferredLanguage;
import com.paylink.integration.dto.BillerInquiryRequest;
import com.paylink.integration.dto.BillerInquiryResponse;
import com.paylink.integration.dto.BillerPaymentRequest;
import com.paylink.integration.dto.BillerPaymentResponse;
import com.paylink.integration.service.BillerGatewayService;
import com.paylink.payment.controller.PaymentController;
import com.paylink.payment.dto.BillInquiryResponse;
import com.paylink.payment.dto.CreateInquiryRequest;
import com.paylink.payment.dto.CreatePaymentRequest;
import com.paylink.payment.dto.PaymentResponse;
import com.paylink.payment.model.PaymentStatus;
import com.paylink.payment.service.PaymentService;
import com.paylink.wallet.dto.CardTopUpRequest;
import com.paylink.wallet.dto.TopUpResponse;
import com.paylink.wallet.model.Customer;
import com.paylink.wallet.service.WalletService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.jpa.hibernate.ddl-auto=validate",
                "spring.flyway.enabled=true"
        }
)
class HardCase1IdempotencyTest {

    private static final int REPETITIONS = 100;
    private static final long ITERATION_TIMEOUT_SECONDS = 15L;
    private static final String BILLER_CODE = "ELECTROCO";
    private static final String METER_NUMBER = "10000001";
    private static final BigDecimal BILL_AMOUNT = new BigDecimal("100.00");
    private static final BigDecimal DIFFERENT_AMOUNT = new BigDecimal("150.00");
    private static final BigDecimal WALLET_FUNDING_AMOUNT = new BigDecimal("200.00");
    private static final String DEMO_CARD_NUMBER = "4111111111111111";
    private static final String DEMO_BCRYPT_HASH =
            "$2a$10$sHIeP.ArZBwvJvDmFIviBONf7Vz5y2GFvIg4hdBeJCCb3.rIy3HLC";

    @LocalServerPort
    private int port;

    @Autowired
    private WalletService walletService;

    @Autowired
    private PaymentService paymentService;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private BillerGatewayService billerGatewayService;

    private HttpClient httpClient;
    private Long electroCoBillerId;
    private Long electroCoServiceId;

    @BeforeEach
    void setUp() {
        httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(ITERATION_TIMEOUT_SECONDS))
                .build();

        electroCoBillerId = jdbcTemplate.queryForObject(
                "SELECT id FROM biller WHERE code = ? AND status = 'ACTIVE'",
                Long.class,
                BILLER_CODE
        );
        electroCoServiceId = jdbcTemplate.queryForObject(
                "SELECT id FROM service WHERE biller_id = ? AND status = 'ACTIVE' ORDER BY id ASC LIMIT 1",
                Long.class,
                electroCoBillerId
        );
        assertThat(electroCoBillerId).isNotNull();
        assertThat(electroCoServiceId).isNotNull();

        when(billerGatewayService.inquire(any(BillerInquiryRequest.class))).thenReturn(
                new BillerInquiryResponse(
                        BILLER_CODE,
                        METER_NUMBER,
                        "HardCase1 Customer",
                        BILL_AMOUNT,
                        "EGP",
                        "2026-12",
                        "UNPAID",
                        "{\"meterNumber\":\"10000001\",\"amountDue\":\"100.00\"}"
                )
        );
        when(billerGatewayService.pay(any(BillerPaymentRequest.class))).thenAnswer(inv -> {
            BillerPaymentRequest req = inv.getArgument(0);
            return new BillerPaymentResponse(
                    BILLER_CODE,
                    req.paymentReference(),
                    "ELC-" + req.paymentReference(),
                    BillerResult.SUCCESS,
                    null,
                    null,
                    "{\"status\":\"SUCCESS\"}",
                    Instant.now()
            );
        });
    }

    @Test
    @Timeout(value = 5, unit = TimeUnit.MINUTES)
    void concurrentDuplicatePayments_OneHundredRepetitions_SinglePaymentSingleChargeAndIdenticalResponse()
            throws Exception {
        int runPrefix = ThreadLocalRandom.current().nextInt(100000, 900000);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        try {
            for (int rep = 0; rep < REPETITIONS; rep++) {
                String phone = String.format("010%06d%02d", runPrefix, rep);
                String email = "hc1_" + runPrefix + "_" + rep + "@paylink.test";
                String idempotencyKey = "hc1-key-" + runPrefix + "-" + rep;

                // Commit customer, wallet funding, and bill inquiry before releasing concurrent HTTP calls
                Customer customer = walletService.createCustomerAccount(
                        "HardCase1 User " + rep,
                        phone,
                        email,
                        DEMO_BCRYPT_HASH,
                        PreferredLanguage.EN
                );
                TopUpResponse funded = walletService.topUpByCard(
                        customer.getId(),
                        new CardTopUpRequest(WALLET_FUNDING_AMOUNT, DEMO_CARD_NUMBER, false)
                );
                Long walletId = funded.walletId();
                String bearerToken = jwtTokenProvider.generateAccessToken(new CustomUserDetails(customer));

                BillInquiryResponse inquiry = paymentService.createInquiry(
                        customer.getId(),
                        new CreateInquiryRequest(
                                electroCoBillerId,
                                electroCoServiceId,
                                Map.of("meterNumber", METER_NUMBER),
                                null
                        )
                );

                String requestJson = objectMapper.writeValueAsString(
                        new CreatePaymentRequest(inquiry.inquiryId(), inquiry.billAmount())
                );

                CountDownLatch readyLatch = new CountDownLatch(2);
                CountDownLatch startLatch = new CountDownLatch(1);

                Callable<HttpResponse<String>> callA = createPaymentCall(
                        bearerToken, idempotencyKey, requestJson, readyLatch, startLatch
                );
                Callable<HttpResponse<String>> callB = createPaymentCall(
                        bearerToken, idempotencyKey, requestJson, readyLatch, startLatch
                );

                Future<HttpResponse<String>> futureA = executor.submit(callA);
                Future<HttpResponse<String>> futureB = executor.submit(callB);

                assertThat(readyLatch.await(ITERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS))
                        .as("Repetition %d: both HTTP worker threads must reach the start gate", rep)
                        .isTrue();
                startLatch.countDown();

                HttpResponse<String> httpA = futureA.get(ITERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                HttpResponse<String> httpB = futureB.get(ITERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS);

                assertThat(httpA.statusCode())
                        .as("Repetition %d: response A HTTP status", rep)
                        .isEqualTo(HttpStatus.CREATED.value());
                assertThat(httpB.statusCode())
                        .as("Repetition %d: response B HTTP status must match original", rep)
                        .isEqualTo(httpA.statusCode());

                PaymentResponse bodyA = objectMapper.readValue(httpA.body(), PaymentResponse.class);
                PaymentResponse bodyB = objectMapper.readValue(httpB.body(), PaymentResponse.class);

                assertThat(bodyA.paymentId()).isNotNull();
                assertThat(bodyA.reference()).isNotBlank();
                assertThat(bodyA.state()).isEqualTo(PaymentStatus.COMPLETED);

                assertThat(bodyB.paymentId())
                        .as("Repetition %d: duplicate request must return the exact same paymentId", rep)
                        .isEqualTo(bodyA.paymentId());
                assertThat(bodyB.reference())
                        .as("Repetition %d: duplicate request must return the exact same reference", rep)
                        .isEqualTo(bodyA.reference());
                assertThat(bodyB.state())
                        .as("Repetition %d: duplicate request must return the exact same state", rep)
                        .isEqualTo(bodyA.state());
                assertThat(bodyA.billAmount()).isEqualByComparingTo(inquiry.billAmount());
                assertThat(bodyA.serviceFee()).isEqualByComparingTo(inquiry.serviceFee());
                assertThat(bodyA.totalAmount()).isEqualByComparingTo(inquiry.totalAmount());
                assertThat(bodyB.billAmount()).isEqualByComparingTo(bodyA.billAmount());
                assertThat(bodyB.serviceFee()).isEqualByComparingTo(bodyA.serviceFee());
                assertThat(bodyB.totalAmount()).isEqualByComparingTo(bodyA.totalAmount());

                Long paymentId = bodyA.paymentId();

                Integer idempotencyRows = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM idempotency_record WHERE customer_id = ? AND idempotency_key = ?",
                        Integer.class,
                        customer.getId(),
                        idempotencyKey
                );
                assertThat(idempotencyRows)
                        .as("Repetition %d: exactly one idempotency_record row must exist", rep)
                        .isEqualTo(1);

                Integer paymentRowsForKey = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM payment WHERE id IN ("
                                + "SELECT payment_id FROM idempotency_record "
                                + "WHERE customer_id = ? AND idempotency_key = ?)",
                        Integer.class,
                        customer.getId(),
                        idempotencyKey
                );
                Integer paymentRowsForCustomer = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM payment WHERE customer_id = ?",
                        Integer.class,
                        customer.getId()
                );
                assertThat(paymentRowsForKey)
                        .as("Repetition %d: exactly one payment row must exist for idempotency key", rep)
                        .isEqualTo(1);
                assertThat(paymentRowsForCustomer)
                        .as("Repetition %d: no second payment row may be created for the customer", rep)
                        .isEqualTo(1);

                // A single completed payment posts exactly 4 ledger_entry rows for payment_id:
                //   2 HOLD rows (-total AVAILABLE, +total HELD on customer wallet)
                //   1 CHARGE row (-total HELD on customer wallet)
                //   1 FEE_INCOME row (+serviceFee AVAILABLE on PLATFORM wallet)
                Integer totalPaymentLedgerRows = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM ledger_entry WHERE payment_id = ?",
                        Integer.class,
                        paymentId
                );
                Integer holdRows = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM ledger_entry WHERE payment_id = ? AND entry_type = 'HOLD'",
                        Integer.class,
                        paymentId
                );
                Integer chargeRows = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM ledger_entry WHERE payment_id = ? AND entry_type = 'CHARGE'",
                        Integer.class,
                        paymentId
                );
                Integer feeIncomeRows = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM ledger_entry WHERE payment_id = ? AND entry_type = 'FEE_INCOME'",
                        Integer.class,
                        paymentId
                );
                assertThat(totalPaymentLedgerRows)
                        .as("Repetition %d: zero duplicate ledger entries allowed (expected 4 rows)", rep)
                        .isEqualTo(4);
                assertThat(holdRows)
                        .as("Repetition %d: exactly one HOLD pair (2 rows) must exist", rep)
                        .isEqualTo(2);
                assertThat(chargeRows)
                        .as("Repetition %d: exactly one CHARGE entry must exist", rep)
                        .isEqualTo(1);
                assertThat(feeIncomeRows)
                        .as("Repetition %d: exactly one FEE_INCOME entry must exist", rep)
                        .isEqualTo(1);

                BigDecimal availableSum = jdbcTemplate.queryForObject(
                        "SELECT COALESCE(SUM(amount), 0.00) FROM ledger_entry "
                                + "WHERE wallet_id = ? AND balance_type = 'AVAILABLE'",
                        BigDecimal.class,
                        walletId
                );
                BigDecimal heldSum = jdbcTemplate.queryForObject(
                        "SELECT COALESCE(SUM(amount), 0.00) FROM ledger_entry "
                                + "WHERE wallet_id = ? AND balance_type = 'HELD'",
                        BigDecimal.class,
                        walletId
                );
                BigDecimal expectedRemaining = WALLET_FUNDING_AMOUNT.subtract(inquiry.totalAmount());
                assertThat(availableSum)
                        .as("Repetition %d: available ledger sum must equal funding - total and never be negative", rep)
                        .isEqualByComparingTo(expectedRemaining)
                        .isGreaterThanOrEqualTo(BigDecimal.ZERO);
                assertThat(heldSum)
                        .as("Repetition %d: held ledger sum must return to 0.00 and never be negative", rep)
                        .isEqualByComparingTo(BigDecimal.ZERO)
                        .isGreaterThanOrEqualTo(BigDecimal.ZERO);
            }
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(ITERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    @Timeout(value = 1, unit = TimeUnit.MINUTES)
    void sameIdempotencyKeyWithDifferentAmount_ReturnsHttp409Conflict() throws Exception {
        int suffix = ThreadLocalRandom.current().nextInt(10000000, 90000000);
        String phone = "012" + suffix;
        String email = "hc1_conflict_" + suffix + "@paylink.test";
        String sharedKey = "hc1-conflict-key-" + suffix;

        Customer customer = walletService.createCustomerAccount(
                "HardCase1 Conflict User",
                phone,
                email,
                DEMO_BCRYPT_HASH,
                PreferredLanguage.EN
        );
        walletService.topUpByCard(
                customer.getId(),
                new CardTopUpRequest(WALLET_FUNDING_AMOUNT, DEMO_CARD_NUMBER, false)
        );
        String bearerToken = jwtTokenProvider.generateAccessToken(new CustomUserDetails(customer));

        BillInquiryResponse inquiry = paymentService.createInquiry(
                customer.getId(),
                new CreateInquiryRequest(
                        electroCoBillerId,
                        electroCoServiceId,
                        Map.of("meterNumber", METER_NUMBER),
                        null
                )
        );

        String firstBody = objectMapper.writeValueAsString(
                new CreatePaymentRequest(inquiry.inquiryId(), inquiry.billAmount())
        );
        HttpResponse<String> firstResponse = sendPaymentPost(bearerToken, sharedKey, firstBody);
        assertThat(firstResponse.statusCode()).isEqualTo(HttpStatus.CREATED.value());
        PaymentResponse firstPayment = objectMapper.readValue(firstResponse.body(), PaymentResponse.class);
        assertThat(firstPayment.state()).isEqualTo(PaymentStatus.COMPLETED);

        String conflictingBody = objectMapper.writeValueAsString(
                new CreatePaymentRequest(inquiry.inquiryId(), DIFFERENT_AMOUNT)
        );
        HttpResponse<String> secondResponse = sendPaymentPost(bearerToken, sharedKey, conflictingBody);

        assertThat(secondResponse.statusCode())
                .as("Reusing the same Idempotency-Key with a different amount must return HTTP 409")
                .isEqualTo(HttpStatus.CONFLICT.value());
        JsonNode errorBody = objectMapper.readTree(secondResponse.body());
        assertThat(errorBody.path("errorCode").asString()).isEqualTo("IDEMPOTENCY_KEY_CONFLICT");

        Integer paymentCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM payment WHERE customer_id = ?",
                Integer.class,
                customer.getId()
        );
        Integer chargeCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM ledger_entry WHERE payment_id = ? AND entry_type = 'CHARGE'",
                Integer.class,
                firstPayment.paymentId()
        );
        assertThat(paymentCount).isEqualTo(1);
        assertThat(chargeCount).isEqualTo(1);
    }

    private Callable<HttpResponse<String>> createPaymentCall(
            String bearerToken,
            String idempotencyKey,
            String requestJson,
            CountDownLatch readyLatch,
            CountDownLatch startLatch
    ) {
        return () -> {
            readyLatch.countDown();
            if (!startLatch.await(ITERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting on startLatch");
            }
            return sendPaymentPost(bearerToken, idempotencyKey, requestJson);
        };
    }

    private HttpResponse<String> sendPaymentPost(String bearerToken, String idempotencyKey, String requestJson)
            throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/payments"))
                .timeout(Duration.ofSeconds(ITERATION_TIMEOUT_SECONDS))
                .header("Authorization", "Bearer " + bearerToken)
                .header(PaymentController.IDEMPOTENCY_KEY_HEADER, idempotencyKey)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(requestJson, StandardCharsets.UTF_8))
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
