package com.paylink.integration;

import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.authentication.security.JwtTokenProvider;
import com.paylink.common.model.PreferredLanguage;
import com.paylink.integration.controller.CallbackController;
import com.paylink.integration.support.EmbeddedBillerMocks.AquaCoMockServer;
import com.paylink.integration.support.EmbeddedBillerMocks.ElectroCoMockServer;
import com.paylink.integration.support.EmbeddedBillerMocks.TopUpNetMockServer;
import com.paylink.integration.util.HmacSignatureVerifier;
import com.paylink.payment.controller.PaymentController;
import com.paylink.payment.dto.BillInquiryResponse;
import com.paylink.payment.dto.CreateInquiryRequest;
import com.paylink.payment.dto.CreatePaymentRequest;
import com.paylink.payment.dto.PaymentResponse;
import com.paylink.payment.model.PaymentStatus;
import com.paylink.wallet.dto.CardTopUpRequest;
import com.paylink.wallet.dto.TopUpResponse;
import com.paylink.wallet.dto.WalletBalanceDto;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Real end-to-end integration tests (real PostgreSQL + Flyway + real Spring Boot context + real
 * Wallet/Payment/Integration/Notification modules + embedded multi-threaded HTTP biller servers)
 * covering Hard Cases #2, #3, #6 (100x concurrency), and NFR-05 Fault Isolation.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.jpa.hibernate.ddl-auto=validate",
                "spring.flyway.enabled=true",
                "paylink.billers.topupnet.shared-secret=hc6-test-topupnet-hmac-secret"
        }
)
class HardCases2_3_6_Nfr05IntegrationTest {

    private static final String TOPUPNET_SECRET = "hc6-test-topupnet-hmac-secret";
    private static final String DEMO_CARD = "4111111111111111";
    private static final String DEMO_HASH =
            "$2a$10$sHIeP.ArZBwvJvDmFIviBONf7Vz5y2GFvIg4hdBeJCCb3.rIy3HLC";

    private static final int HARD_CASE_6_REPETITIONS = 100;
    private static final int HARD_CASE_6_CONCURRENT_WAVE = 4;
    private static final long MAX_HARD_CASE_2_DURATION_MS = 10_500L;
    private static final long MIN_HARD_CASE_2_DURATION_MS = 9_700L;

    private static ElectroCoMockServer electroCoMock;
    private static AquaCoMockServer aquaCoMock;
    private static TopUpNetMockServer topUpNetMock;

    @LocalServerPort
    private int port;

    @Autowired
    private WalletService walletService;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private HmacSignatureVerifier hmacSignatureVerifier;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private HttpClient httpClient;
    private Long electroCoBillerId;
    private Long electroCoServiceId;
    private Long aquaCoBillerId;
    private Long aquaCoServiceId;
    private Long topUpNetBillerId;
    private Long topUpNetServiceId;
    private Long platformWalletId;

    @BeforeAll
    static void startMockServers() throws IOException {
        electroCoMock = new ElectroCoMockServer();
        aquaCoMock = new AquaCoMockServer();
        topUpNetMock = new TopUpNetMockServer();
    }

    @AfterAll
    static void stopMockServers() {
        if (electroCoMock != null) {
            electroCoMock.close();
        }
        if (aquaCoMock != null) {
            aquaCoMock.close();
        }
        if (topUpNetMock != null) {
            topUpNetMock.close();
        }
    }

    @DynamicPropertySource
    static void registerMockUrls(DynamicPropertyRegistry registry) {
        registry.add("paylink.billers.electroco.base-url", () -> electroCoMock.baseUrl());
        registry.add("paylink.billers.aquaco.base-url", () -> aquaCoMock.baseUrl());
        registry.add("paylink.billers.topupnet.base-url", () -> topUpNetMock.baseUrl());
    }

    @BeforeEach
    void setUp() {
        electroCoMock.reset();
        aquaCoMock.reset();
        topUpNetMock.reset();

        httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .build();

        electroCoBillerId = queryBillerId("ELECTROCO");
        electroCoServiceId = queryServiceId(electroCoBillerId);
        aquaCoBillerId = queryBillerId("AQUACO");
        aquaCoServiceId = queryServiceId(aquaCoBillerId);
        topUpNetBillerId = queryBillerId("TOPUPNET");
        topUpNetServiceId = queryServiceId(topUpNetBillerId);
        platformWalletId = jdbcTemplate.queryForObject(
                "SELECT id FROM wallet WHERE wallet_type = 'PLATFORM'",
                Long.class
        );
    }

    // =========================================================================
    // Hard Case #2 — ElectroCo 12s Timeout (NFR-04)
    // =========================================================================

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    void hardCase2_ElectroCo12sTimeout_AbortsWithin10_5sTransitionsUnknownKeepsFundsHeldAndNotifies()
            throws Exception {
        FundedCustomer customer = createFundedCustomer("hc2", new BigDecimal("500.00"));

        // Step 1: Real inquiry against ElectroCo mock (also warms up HTTP client / Jackson / DB pool)
        BillInquiryResponse inquiry = postInquiry(
                customer.token(),
                new CreateInquiryRequest(
                        electroCoBillerId, electroCoServiceId, Map.of("meterNumber", "10000001"), null
                )
        );
        assertThat(inquiry.billAmount()).isEqualByComparingTo("350.00");
        assertThat(inquiry.serviceFee()).isEqualByComparingTo("2.50");
        assertThat(inquiry.totalAmount()).isEqualByComparingTo("352.50");

        // Configure ElectroCo /pay to hang for 12s (exceeds BILLER_TIMEOUT_SECONDS=10)
        electroCoMock.setPayDelayMillis(12_000L);

        // Step 2: Execute real payment over HTTP and measure wall-clock elapsed time
        long startNanos = System.nanoTime();
        HttpResponse<String> httpResponse = postPaymentRaw(
                customer.token(),
                "hc2-timeout-" + ThreadLocalRandom.current().nextInt(100000, 999999),
                new CreatePaymentRequest(inquiry.inquiryId(), inquiry.billAmount())
        );
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

        assertThat(httpResponse.statusCode()).isEqualTo(HttpStatus.CREATED.value());
        PaymentResponse payment = objectMapper.readValue(httpResponse.body(), PaymentResponse.class);

        // Strict NFR-04 timing assertion: aborts cleanly at ~10s and completes within <= 10.5s
        assertThat(elapsedMillis)
                .as("ElectroCo 12s delay must abort at configured 10s timeout (actual: %d ms)", elapsedMillis)
                .isBetween(MIN_HARD_CASE_2_DURATION_MS, MAX_HARD_CASE_2_DURATION_MS);

        assertThat(payment.state()).isEqualTo(PaymentStatus.UNKNOWN);
        assertThat(payment.nextRetryAt()).isNotNull();

        // Exact PaymentTransition audit trail: INITIATED -> FUNDS_HELD -> SENT_TO_BILLER -> UNKNOWN
        List<Map<String, Object>> transitions = queryTransitions(payment.paymentId());
        assertThat(transitions).hasSize(3);
        assertThat(transitions.get(0).get("from_state")).isEqualTo("INITIATED");
        assertThat(transitions.get(0).get("to_state")).isEqualTo("FUNDS_HELD");
        assertThat(transitions.get(1).get("from_state")).isEqualTo("FUNDS_HELD");
        assertThat(transitions.get(1).get("to_state")).isEqualTo("SENT_TO_BILLER");
        assertThat(transitions.get(2).get("from_state")).isEqualTo("SENT_TO_BILLER");
        assertThat(transitions.get(2).get("to_state")).isEqualTo("UNKNOWN");
        for (Map<String, Object> row : transitions) {
            String reason = row.get("reason") != null ? row.get("reason").toString() : "";
            String billerResp = row.get("biller_response") != null ? row.get("biller_response").toString() : "";
            assertThat(reason).doesNotContain("java.net.").doesNotContain("Exception").doesNotContain("at com.paylink");
            assertThat(billerResp).doesNotContain(TOPUPNET_SECRET);
        }

        // Verify retry metadata persisted in payment row
        Map<String, Object> paymentRow = jdbcTemplate.queryForMap(
                "SELECT state, unknown_retry_count, next_retry_at, unknown_since FROM payment WHERE id = ?",
                payment.paymentId()
        );
        assertThat(paymentRow.get("state")).isEqualTo("UNKNOWN");
        assertThat(((Number) paymentRow.get("unknown_retry_count")).intValue()).isEqualTo(0);
        assertThat(paymentRow.get("next_retry_at")).isNotNull();
        assertThat(paymentRow.get("unknown_since")).isNotNull();

        // Verify wallet balances: HELD intact (352.50), AVAILABLE NOT auto-refunded (147.50), 0 RELEASE/CHARGE
        BigDecimal availableSum = queryWalletBucketSum(customer.walletId(), "AVAILABLE");
        BigDecimal heldSum = queryWalletBucketSum(customer.walletId(), "HELD");
        assertThat(availableSum).isEqualByComparingTo("147.50");
        assertThat(heldSum).isEqualByComparingTo("352.50");

        WalletBalanceDto walletDto = walletService.getBalance(customer.walletId());
        assertThat(walletDto.availableBalance()).isEqualByComparingTo("147.50");
        assertThat(walletDto.heldBalance()).isEqualByComparingTo("352.50");

        assertThat(countLedgerEntries(payment.paymentId(), "RELEASE")).isZero();
        assertThat(countLedgerEntries(payment.paymentId(), "CHARGE")).isZero();
        assertThat(countLedgerEntries(payment.paymentId(), "FEE_INCOME")).isZero();

        // Verify "processing" (PAYMENT_UNKNOWN) notifications triggered for SMS + PUSH
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            List<Map<String, Object>> notifications = queryNotifications(customer.customerId(), "PAYMENT_UNKNOWN");
            assertThat(notifications).extracting(n -> n.get("channel").toString())
                    .containsExactlyInAnyOrder("SMS", "PUSH");
            for (Map<String, Object> n : notifications) {
                assertThat(n.get("message").toString())
                        .contains(payment.reference())
                        .contains("Pending Confirmation");
            }
        });
    }

    // =========================================================================
    // Hard Case #3 — AquaCo SOAP XML Refusal
    // =========================================================================

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    void hardCase3_AquaCoSoapXmlRefusal_ReleasesHoldRefundsAndNotifiesWithoutRawXmlLeak() throws Exception {
        BigDecimal initialBalance = new BigDecimal("500.00");
        FundedCustomer customer = createFundedCustomer("hc3", initialBalance);

        // Inquiry succeeds against AquaCo SOAP mock (200.00 bill + 2.50 fee = 202.50)
        BillInquiryResponse inquiry = postInquiry(
                customer.token(),
                new CreateInquiryRequest(
                        aquaCoBillerId, aquaCoServiceId, Map.of("subscriberNumber", "WTR-100001"), null
                )
        );
        assertThat(inquiry.billAmount()).isEqualByComparingTo("200.00");
        assertThat(inquiry.serviceFee()).isEqualByComparingTo("2.50");
        assertThat(inquiry.totalAmount()).isEqualByComparingTo("202.50");

        // Configure AquaCo SOAP mock to return HTTP 422 SOAP XML Fault (AQ_ERR_OVERPAYMENT_REJECTED)
        aquaCoMock.setRefusePayments(true);
        aquaCoMock.setRefusalErrorCode("AQ_ERR_OVERPAYMENT_REJECTED");

        HttpResponse<String> httpResponse = postPaymentRaw(
                customer.token(),
                "hc3-aquaco-refusal-" + ThreadLocalRandom.current().nextInt(100000, 999999),
                new CreatePaymentRequest(inquiry.inquiryId(), inquiry.billAmount())
        );

        assertThat(httpResponse.statusCode()).isEqualTo(HttpStatus.CREATED.value());
        PaymentResponse payment = objectMapper.readValue(httpResponse.body(), PaymentResponse.class);
        assertThat(payment.state()).isEqualTo(PaymentStatus.REFUNDED);

        // Exact state machine path in payment_transition:
        // INITIATED -> FUNDS_HELD -> SENT_TO_BILLER -> FAILED -> REFUNDED
        List<Map<String, Object>> transitions = queryTransitions(payment.paymentId());
        assertThat(transitions).hasSize(4);
        assertThat(transitions.get(0).get("from_state")).isEqualTo("INITIATED");
        assertThat(transitions.get(0).get("to_state")).isEqualTo("FUNDS_HELD");
        assertThat(transitions.get(1).get("from_state")).isEqualTo("FUNDS_HELD");
        assertThat(transitions.get(1).get("to_state")).isEqualTo("SENT_TO_BILLER");
        assertThat(transitions.get(2).get("from_state")).isEqualTo("SENT_TO_BILLER");
        assertThat(transitions.get(2).get("to_state")).isEqualTo("FAILED");
        assertThat(transitions.get(3).get("from_state")).isEqualTo("FAILED");
        assertThat(transitions.get(3).get("to_state")).isEqualTo("REFUNDED");

        // Verify full HOLD atomically released back to AVAILABLE via SUM(ledger_entry)
        BigDecimal availableSum = queryWalletBucketSum(customer.walletId(), "AVAILABLE");
        BigDecimal heldSum = queryWalletBucketSum(customer.walletId(), "HELD");
        assertThat(availableSum).isEqualByComparingTo(initialBalance);
        assertThat(heldSum).isEqualByComparingTo("0.00");

        WalletBalanceDto walletDto = walletService.getBalance(customer.walletId());
        assertThat(walletDto.availableBalance()).isEqualByComparingTo(initialBalance);
        assertThat(walletDto.heldBalance()).isEqualByComparingTo("0.00");

        assertThat(countLedgerEntries(payment.paymentId(), "HOLD")).isEqualTo(2);
        assertThat(countLedgerEntries(payment.paymentId(), "RELEASE")).isEqualTo(2);
        assertThat(countLedgerEntries(payment.paymentId(), "CHARGE")).isZero();
        assertThat(countLedgerEntries(payment.paymentId(), "FEE_INCOME")).isZero();

        // Verify SMS + Push notifications contain a clear customer-safe reason with ZERO raw XML tags
        assertThat(payment.failureReason())
                .isNotBlank()
                .doesNotContain("<soap:")
                .doesNotContain("<faultcode>")
                .doesNotContain("<aq:")
                .doesNotContain("</");

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            List<Map<String, Object>> notifications = queryNotifications(customer.customerId(), "PAYMENT_FAILED");
            assertThat(notifications).extracting(n -> n.get("channel").toString())
                    .containsExactlyInAnyOrder("SMS", "PUSH");
            for (Map<String, Object> n : notifications) {
                String msg = n.get("message").toString();
                assertThat(msg)
                        .contains(payment.reference())
                        .contains("AquaCo")
                        .contains("Reason:")
                        .doesNotContain("<soap:Fault>")
                        .doesNotContain("<faultcode>")
                        .doesNotContain("<faultstring>")
                        .doesNotContain("<aq:")
                        .doesNotContain("</");
            }
        });
    }

    // =========================================================================
    // Hard Case #6 — Duplicate TopUpNet Callbacks (100x Concurrency — NFR-01)
    // =========================================================================

    @Test
    @Timeout(value = 5, unit = TimeUnit.MINUTES)
    void hardCase6_DuplicateTopUpNetCallbacks_100RepetitionsConcurrentWaves_CompletesOnceAndLogsEveryDuplicate()
            throws Exception {
        BigDecimal platformFeeBefore = queryWalletBucketSum(platformWalletId, "AVAILABLE");
        ExecutorService wavePool = Executors.newFixedThreadPool(HARD_CASE_6_CONCURRENT_WAVE);
        int totalProcessed = 0;
        int totalDuplicateIgnored = 0;
        int runId = ThreadLocalRandom.current().nextInt(10000, 99999);

        try {
            for (int rep = 0; rep < HARD_CASE_6_REPETITIONS; rep++) {
                FundedCustomer customer = createFundedCustomer("hc6_" + runId + "_" + rep, new BigDecimal("200.00"));
                BigDecimal topUpAmount = new BigDecimal("50.00");

                BillInquiryResponse inquiry = postInquiry(
                        customer.token(),
                        new CreateInquiryRequest(
                                topUpNetBillerId, topUpNetServiceId,
                                Map.of("mobileNumber", customer.phone()), topUpAmount
                        )
                );
                // TopUpNet fee rule: 1.5% min 1.00 EGP -> 50.00 * 0.015 = 0.75 -> min 1.00 EGP
                assertThat(inquiry.serviceFee()).isEqualByComparingTo("1.00");
                assertThat(inquiry.totalAmount()).isEqualByComparingTo("51.00");

                HttpResponse<String> payHttp = postPaymentRaw(
                        customer.token(),
                        "hc6-pay-" + runId + "-" + rep,
                        new CreatePaymentRequest(inquiry.inquiryId(), topUpAmount)
                );
                assertThat(payHttp.statusCode()).isEqualTo(HttpStatus.CREATED.value());
                PaymentResponse payment = objectMapper.readValue(payHttp.body(), PaymentResponse.class);
                assertThat(payment.state()).isEqualTo(PaymentStatus.SENT_TO_BILLER);

                String eventId = "TUN-EVT-" + runId + "-" + rep;
                String billerRef = "TUN-REF-" + runId + "-" + rep;
                String callbackJson = buildTopUpNetCallbackJson(
                        eventId, payment.reference(), billerRef, customer.phone(), "50.00", "success"
                );
                String validSignature = hmacSignatureVerifier.computeHmacSha256Hex(
                        callbackJson.getBytes(StandardCharsets.UTF_8), TOPUPNET_SECRET
                );

                // Fire concurrent wave of identical signed callbacks simultaneously
                CountDownLatch ready = new CountDownLatch(HARD_CASE_6_CONCURRENT_WAVE);
                CountDownLatch start = new CountDownLatch(1);
                List<Future<HttpResponse<String>>> futures = new ArrayList<>();
                for (int w = 0; w < HARD_CASE_6_CONCURRENT_WAVE; w++) {
                    futures.add(wavePool.submit(() -> {
                        ready.countDown();
                        if (!start.await(10, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("Start gate timed out");
                        }
                        return postTopUpNetCallbackRaw(callbackJson, validSignature);
                    }));
                }
                assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
                start.countDown();

                for (Future<HttpResponse<String>> f : futures) {
                    HttpResponse<String> cbResp = f.get(15, TimeUnit.SECONDS);
                    assertThat(cbResp.statusCode())
                            .as("Repetition %d: every duplicate callback must return HTTP 200", rep)
                            .isEqualTo(HttpStatus.OK.value());
                }

                // Verify payment completed exactly once
                String finalState = jdbcTemplate.queryForObject(
                        "SELECT state FROM payment WHERE id = ?", String.class, payment.paymentId()
                );
                assertThat(finalState).isEqualTo("COMPLETED");
                assertThat(queryTransitions(payment.paymentId())).hasSize(3);

                // Verify exactly 1 CHARGE and 1 FEE_INCOME on PLATFORM wallet (zero double-capture)
                assertThat(countLedgerEntries(payment.paymentId(), "CHARGE")).isEqualTo(1);
                assertThat(countLedgerEntries(payment.paymentId(), "FEE_INCOME")).isEqualTo(1);
                assertThat(countPlatformLedgerEntries(payment.paymentId(), "FEE_INCOME")).isEqualTo(1);
                assertThat(queryWalletBucketSum(customer.walletId(), "AVAILABLE")).isEqualByComparingTo("149.00");
                assertThat(queryWalletBucketSum(customer.walletId(), "HELD")).isEqualByComparingTo("0.00");

                // Verify callback audit rows: 1 PROCESSED + (WAVE - 1) DUPLICATE_IGNORED
                int processedForRef = countCallbacks(payment.reference(), "PROCESSED");
                int dupForRef = countCallbacks(payment.reference(), "DUPLICATE_IGNORED");
                assertThat(processedForRef).isEqualTo(1);
                assertThat(dupForRef).isEqualTo(HARD_CASE_6_CONCURRENT_WAVE - 1);
                totalProcessed += processedForRef;
                totalDuplicateIgnored += dupForRef;
            }
        } finally {
            wavePool.shutdownNow();
        }

        assertThat(totalProcessed).isEqualTo(HARD_CASE_6_REPETITIONS);
        assertThat(totalDuplicateIgnored).isEqualTo(HARD_CASE_6_REPETITIONS * (HARD_CASE_6_CONCURRENT_WAVE - 1));

        // Verify PLATFORM wallet increased by exact 100 * 1.00 = 100.00 EGP with zero drift
        BigDecimal platformFeeAfter = queryWalletBucketSum(platformWalletId, "AVAILABLE");
        assertThat(platformFeeAfter.subtract(platformFeeBefore))
                .isEqualByComparingTo(new BigDecimal("100.00"));
    }

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    void hardCase6_EdgeCases_InvalidSignatureReturns401AndLateFailedCallbackAfterCompletedIgnored()
            throws Exception {
        FundedCustomer customer = createFundedCustomer("hc6edge", new BigDecimal("200.00"));
        BillInquiryResponse inquiry = postInquiry(
                customer.token(),
                new CreateInquiryRequest(
                        topUpNetBillerId, topUpNetServiceId,
                        Map.of("mobileNumber", customer.phone()), new BigDecimal("50.00")
                )
        );
        HttpResponse<String> payHttp = postPaymentRaw(
                customer.token(),
                "hc6-edge-" + ThreadLocalRandom.current().nextInt(100000, 999999),
                new CreatePaymentRequest(inquiry.inquiryId(), new BigDecimal("50.00"))
        );
        PaymentResponse payment = objectMapper.readValue(payHttp.body(), PaymentResponse.class);
        assertThat(payment.state()).isEqualTo(PaymentStatus.SENT_TO_BILLER);

        // Edge 1: Invalid HMAC signature -> HTTP 401, INVALID_SIGNATURE persisted, payment stays SENT_TO_BILLER
        String successJson = buildTopUpNetCallbackJson(
                "TUN-EDGE-OK-" + payment.paymentId(), payment.reference(), "TUN-BR-1",
                customer.phone(), "50.00", "success"
        );
        HttpResponse<String> badSigResp = postTopUpNetCallbackRaw(successJson, "0000badsignature0000");
        assertThat(badSigResp.statusCode()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
        assertThat(countCallbacks(payment.reference(), "INVALID_SIGNATURE")).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT state FROM payment WHERE id = ?", String.class, payment.paymentId()
        )).isEqualTo("SENT_TO_BILLER");
        assertThat(queryWalletBucketSum(customer.walletId(), "HELD")).isEqualByComparingTo("51.00");
        assertThat(countLedgerEntries(payment.paymentId(), "CHARGE")).isZero();

        // Complete the payment with a valid HMAC-signed success callback
        String validSuccessSig = hmacSignatureVerifier.computeHmacSha256Hex(
                successJson.getBytes(StandardCharsets.UTF_8), TOPUPNET_SECRET
        );
        HttpResponse<String> okResp = postTopUpNetCallbackRaw(successJson, validSuccessSig);
        assertThat(okResp.statusCode()).isEqualTo(HttpStatus.OK.value());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT state FROM payment WHERE id = ?", String.class, payment.paymentId()
        )).isEqualTo("COMPLETED");
        assertThat(countLedgerEntries(payment.paymentId(), "CHARGE")).isEqualTo(1);

        // Edge 2: Late conflicting FAILED callback (different eventId) after COMPLETED ->
        // must return HTTP 200, state stays COMPLETED, 0 RELEASE/refund, and logged as STATE_MISMATCH/DUPLICATE_IGNORED
        String lateFailedEventId = "TUN-EDGE-LATE-FAIL-" + payment.paymentId();
        String lateFailedJson = buildTopUpNetCallbackJson(
                lateFailedEventId, payment.reference(), "TUN-BR-LATE",
                customer.phone(), "50.00", "failed"
        );
        String validFailSig = hmacSignatureVerifier.computeHmacSha256Hex(
                lateFailedJson.getBytes(StandardCharsets.UTF_8), TOPUPNET_SECRET
        );
        HttpResponse<String> lateResp = postTopUpNetCallbackRaw(lateFailedJson, validFailSig);
        assertThat(lateResp.statusCode()).isEqualTo(HttpStatus.OK.value());
        assertThat(lateResp.body()).contains("\"STATE_MISMATCH\"");

        assertThat(jdbcTemplate.queryForObject(
                "SELECT state FROM payment WHERE id = ?", String.class, payment.paymentId()
        )).isEqualTo("COMPLETED");
        assertThat(countLedgerEntries(payment.paymentId(), "RELEASE")).isZero();
        assertThat(countLedgerEntries(payment.paymentId(), "CHARGE")).isEqualTo(1);
        assertThat(queryWalletBucketSum(customer.walletId(), "AVAILABLE")).isEqualByComparingTo("149.00");

        String lateCallbackStatus = jdbcTemplate.queryForObject(
                "SELECT processing_status FROM biller_callback WHERE external_event_id = ?",
                String.class,
                lateFailedEventId
        );
        assertThat(lateCallbackStatus)
                .as("Late conflicting callback on already-COMPLETED payment must be recorded as STATE_MISMATCH")
                .isEqualTo("STATE_MISMATCH");
    }

    // =========================================================================
    // NFR-05 — Fault Isolation Under Concurrent Outage
    // =========================================================================

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    void nfr05_ElectroCoOutageUnderConcurrentLoad_ZeroFailureRateOnHealthyAquaCoAndTopUpNet()
            throws Exception {
        final int perBillerCount = 3;
        final int totalConcurrent = perBillerCount * 3;
        final BigDecimal startingFunds = new BigDecimal("600.00");
        BigDecimal platformBefore = queryWalletBucketSum(platformWalletId, "AVAILABLE");

        // Pre-fund 9 distinct customers and create all inquiries before triggering ElectroCo outage
        List<PreparedPayment> electroTasks = new ArrayList<>();
        List<PreparedPayment> aquaTasks = new ArrayList<>();
        List<PreparedPayment> topUpTasks = new ArrayList<>();

        for (int i = 0; i < perBillerCount; i++) {
            FundedCustomer ecCust = createFundedCustomer("nfr05_ec_" + i, startingFunds);
            BillInquiryResponse ecInq = postInquiry(ecCust.token(), new CreateInquiryRequest(
                    electroCoBillerId, electroCoServiceId, Map.of("meterNumber", "1000000" + (i + 1)), null
            ));
            electroTasks.add(new PreparedPayment("ELECTROCO", ecCust, ecInq));

            FundedCustomer aqCust = createFundedCustomer("nfr05_aq_" + i, startingFunds);
            BillInquiryResponse aqInq = postInquiry(aqCust.token(), new CreateInquiryRequest(
                    aquaCoBillerId, aquaCoServiceId, Map.of("subscriberNumber", "WTR-20000" + (i + 1)), null
            ));
            aquaTasks.add(new PreparedPayment("AQUACO", aqCust, aqInq));

            FundedCustomer tuCust = createFundedCustomer("nfr05_tu_" + i, startingFunds);
            BillInquiryResponse tuInq = postInquiry(tuCust.token(), new CreateInquiryRequest(
                    topUpNetBillerId, topUpNetServiceId,
                    Map.of("mobileNumber", tuCust.phone()), new BigDecimal("50.00")
            ));
            topUpTasks.add(new PreparedPayment("TOPUPNET", tuCust, tuInq));
        }

        // Simulate ElectroCo total hang (12s delay > 10s timeout) while AquaCo & TopUpNet remain healthy
        electroCoMock.setPayDelayMillis(12_000L);

        ExecutorService pool = Executors.newFixedThreadPool(totalConcurrent);
        CountDownLatch ready = new CountDownLatch(totalConcurrent);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<TimedPaymentOutcome>> futures = new ArrayList<>();
        int runId = ThreadLocalRandom.current().nextInt(10000, 99999);

        List<PreparedPayment> allTasks = new ArrayList<>();
        allTasks.addAll(electroTasks);
        allTasks.addAll(aquaTasks);
        allTasks.addAll(topUpTasks);

        try {
            for (int idx = 0; idx < allTasks.size(); idx++) {
                PreparedPayment task = allTasks.get(idx);
                String key = "nfr05-" + runId + "-" + task.billerCode() + "-" + idx;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Start latch timed out");
                    }
                    long t0 = System.nanoTime();
                    HttpResponse<String> resp = postPaymentRaw(
                            task.customer().token(),
                            key,
                            new CreatePaymentRequest(task.inquiry().inquiryId(), task.inquiry().billAmount())
                    );
                    long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
                    PaymentResponse body = (resp.statusCode() == HttpStatus.CREATED.value())
                            ? objectMapper.readValue(resp.body(), PaymentResponse.class)
                            : null;
                    return new TimedPaymentOutcome(task, resp.statusCode(), body, ms);
                }));
            }

            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<TimedPaymentOutcome> outcomes = new ArrayList<>();
            for (Future<TimedPaymentOutcome> f : futures) {
                outcomes.add(f.get(30, TimeUnit.SECONDS));
            }

            // 1. Assert 0% failure rate AND fast completion on healthy AquaCo & TopUpNet
            for (TimedPaymentOutcome o : outcomes) {
                assertThat(o.httpStatus()).isEqualTo(HttpStatus.CREATED.value());
                assertThat(o.response()).isNotNull();

                if ("AQUACO".equals(o.task().billerCode())) {
                    assertThat(o.response().state()).isEqualTo(PaymentStatus.COMPLETED);
                    assertThat(o.elapsedMs())
                            .as("Healthy AquaCo must not be starved by ElectroCo 10s hang (actual: %d ms)",
                                    o.elapsedMs())
                            .isLessThan(5_000L);
                    assertThat(queryWalletBucketSum(o.task().customer().walletId(), "AVAILABLE"))
                            .isEqualByComparingTo("397.50"); // 600 - (200 + 2.50)
                    assertThat(queryWalletBucketSum(o.task().customer().walletId(), "HELD"))
                            .isEqualByComparingTo("0.00");
                } else if ("TOPUPNET".equals(o.task().billerCode())) {
                    assertThat(o.response().state()).isEqualTo(PaymentStatus.SENT_TO_BILLER);
                    assertThat(o.elapsedMs())
                            .as("Healthy TopUpNet must not be starved by ElectroCo 10s hang (actual: %d ms)",
                                    o.elapsedMs())
                            .isLessThan(5_000L);
                    assertThat(queryWalletBucketSum(o.task().customer().walletId(), "AVAILABLE"))
                            .isEqualByComparingTo("549.00"); // 600 - (50 + 1.00)
                    assertThat(queryWalletBucketSum(o.task().customer().walletId(), "HELD"))
                            .isEqualByComparingTo("51.00");
                } else {
                    // ElectroCo timed-out payments move cleanly to UNKNOWN with full amount HELD
                    assertThat(o.response().state()).isEqualTo(PaymentStatus.UNKNOWN);
                    assertThat(queryWalletBucketSum(o.task().customer().walletId(), "AVAILABLE"))
                            .isEqualByComparingTo("247.50"); // 600 - (350 + 2.50)
                    assertThat(queryWalletBucketSum(o.task().customer().walletId(), "HELD"))
                            .isEqualByComparingTo("352.50");
                    assertThat(countLedgerEntries(o.response().paymentId(), "RELEASE")).isZero();
                    assertThat(countLedgerEntries(o.response().paymentId(), "CHARGE")).isZero();
                }
            }

            // 2. Verify PLATFORM wallet exact fee income delta: 3 AquaCo fees * 2.50 = 7.50 EGP
            BigDecimal platformAfter = queryWalletBucketSum(platformWalletId, "AVAILABLE");
            assertThat(platformAfter.subtract(platformBefore))
                    .isEqualByComparingTo(new BigDecimal("7.50"));
        } finally {
            pool.shutdownNow();
        }
    }

    // =========================================================================
    // Helper Methods
    // =========================================================================

    private FundedCustomer createFundedCustomer(String tag, BigDecimal initialBalance) {
        int rand = ThreadLocalRandom.current().nextInt(10000000, 99999999);
        String phone = "010" + rand;
        String email = tag + "_" + rand + "@paylink.test";
        Customer customer = walletService.createCustomerAccount(
                "User " + tag,
                phone,
                email,
                DEMO_HASH,
                PreferredLanguage.EN
        );
        TopUpResponse topUp = walletService.topUpByCard(
                customer.getId(),
                new CardTopUpRequest(initialBalance, DEMO_CARD, false)
        );
        String token = jwtTokenProvider.generateAccessToken(new CustomUserDetails(customer));
        return new FundedCustomer(customer.getId(), topUp.walletId(), phone, token);
    }

    private BillInquiryResponse postInquiry(String bearerToken, CreateInquiryRequest request) throws Exception {
        HttpRequest httpReq = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/inquiries"))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + bearerToken)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        objectMapper.writeValueAsString(request), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> resp = httpClient.send(httpReq, HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode())
                .as("POST /api/v1/inquiries body: %s", resp.body())
                .isEqualTo(HttpStatus.CREATED.value());
        return objectMapper.readValue(resp.body(), BillInquiryResponse.class);
    }

    private HttpResponse<String> postPaymentRaw(
            String bearerToken, String idempotencyKey, CreatePaymentRequest request
    ) throws Exception {
        HttpRequest httpReq = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/payments"))
                .timeout(Duration.ofSeconds(25))
                .header("Authorization", "Bearer " + bearerToken)
                .header(PaymentController.IDEMPOTENCY_KEY_HEADER, idempotencyKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        objectMapper.writeValueAsString(request), StandardCharsets.UTF_8))
                .build();
        return httpClient.send(httpReq, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postTopUpNetCallbackRaw(String jsonBody, String signature) throws Exception {
        HttpRequest httpReq = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/callbacks/topupnet"))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .header(CallbackController.TOPUPNET_SIGNATURE_HEADER, signature)
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                .build();
        return httpClient.send(httpReq, HttpResponse.BodyHandlers.ofString());
    }

    private String buildTopUpNetCallbackJson(
            String eventId, String paymentRef, String billerRef, String mobile, String amount, String status
    ) {
        return """
                {"eventId":"%s","reference":"%s","billerReference":"%s","mobileNumber":"%s","amount":"%s","currency":"EGP","status":"%s","timestamp":"%s"}"""
                .formatted(eventId, paymentRef, billerRef, mobile, amount, status, Instant.now());
    }

    private Long queryBillerId(String code) {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM biller WHERE code = ? AND status = 'ACTIVE'", Long.class, code
        );
    }

    private Long queryServiceId(Long billerId) {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM service WHERE biller_id = ? AND status = 'ACTIVE' ORDER BY id ASC LIMIT 1",
                Long.class,
                billerId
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

    private int countLedgerEntries(Long paymentId, String entryType) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM ledger_entry WHERE payment_id = ? AND entry_type = ?",
                Integer.class,
                paymentId,
                entryType
        );
        return count != null ? count : 0;
    }

    private int countPlatformLedgerEntries(Long paymentId, String entryType) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM ledger_entry WHERE payment_id = ? AND wallet_id = ? AND entry_type = ?",
                Integer.class,
                paymentId,
                platformWalletId,
                entryType
        );
        return count != null ? count : 0;
    }

    private int countCallbacks(String paymentRef, String processingStatus) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM biller_callback WHERE callback_reference = ? AND processing_status = ?",
                Integer.class,
                paymentRef,
                processingStatus
        );
        return count != null ? count : 0;
    }

    private List<Map<String, Object>> queryTransitions(Long paymentId) {
        return jdbcTemplate.queryForList(
                "SELECT from_state, to_state, reason, biller_response, transitioned_at "
                        + "FROM payment_transition WHERE payment_id = ? ORDER BY transitioned_at ASC, id ASC",
                paymentId
        );
    }

    private List<Map<String, Object>> queryNotifications(Long userId, String messageType) {
        return jdbcTemplate.queryForList(
                "SELECT channel, message_type, message, status FROM notification "
                        + "WHERE user_id = ? AND message_type = ? ORDER BY id ASC",
                userId,
                messageType
        );
    }

    private record FundedCustomer(Long customerId, Long walletId, String phone, String token) {
    }

    private record PreparedPayment(String billerCode, FundedCustomer customer, BillInquiryResponse inquiry) {
    }

    private record TimedPaymentOutcome(
            PreparedPayment task, int httpStatus, PaymentResponse response, long elapsedMs
    ) {
    }
}
