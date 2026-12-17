package com.paylink.notification;



import com.paylink.common.model.BillerResult;
import com.paylink.common.model.PreferredLanguage;
import com.paylink.common.service.ConfigurationService;
import com.paylink.integration.dto.BillerInquiryResponse;
import com.paylink.integration.dto.BillerPaymentRequest;
import com.paylink.integration.dto.BillerPaymentResponse;
import com.paylink.integration.service.BillerGatewayService;
import com.paylink.notification.model.Channel;
import com.paylink.notification.model.DeliveryStatus;
import com.paylink.notification.model.Notification;
import com.paylink.notification.repository.NotificationRepository;
import com.paylink.notification.sender.SmsSender;
import com.paylink.notification.service.NotificationService;
import com.paylink.payment.dto.BillInquiryResponse;
import com.paylink.payment.dto.CreateInquiryRequest;
import com.paylink.payment.dto.CreatePaymentRequest;
import com.paylink.payment.dto.PaymentResponse;
import com.paylink.payment.model.Payment;
import com.paylink.payment.model.PaymentStatus;
import com.paylink.payment.repository.PaymentRepository;
import com.paylink.payment.service.PaymentService;
import com.paylink.wallet.dto.CardTopUpRequest;
import com.paylink.wallet.model.Customer;
import com.paylink.wallet.service.WalletService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

// The production Flyway scripts intentionally target PostgreSQL 16. Do not use H2 for this test.
@Testcontainers
@SpringBootTest(properties = {
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
        "spring.kafka.consumer.auto-offset-reset=earliest",
        "spring.kafka.listener.auto-startup=true",
        "paylink.notification.retry-poll-ms=3600000"
})
@EmbeddedKafka(partitions = 1, topics = {
        "paylink.payment-events", "paylink.payment-events.dlq", "paylink.reconciliation-events"
})
@DirtiesContext
class HardCase5NotificationKafkaIntegrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("paylink")
            .withUsername("paylink")
            .withPassword("paylink");

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
        registry.add("spring.flyway.enabled", () -> true);
    }

    @Autowired
    private NotificationRepository notificationRepository;
    @Autowired
    private NotificationService notificationService;
    @Autowired
    private SmsSender smsSender;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private ConfigurationService configurationService;
    @Autowired
    private WalletService walletService;
    @Autowired
    private PaymentService paymentService;
    @Autowired
    private PaymentRepository paymentRepository;
    @MockitoBean
    private BillerGatewayService billerGatewayService;

    private String previousRetryConfig;

    @AfterEach
    void cleanUp() {
        smsSender.setSimulatedOutage(false);
        if (previousRetryConfig != null) {
            jdbcTemplate.update("UPDATE configuration SET value = ? WHERE config_key = ?",
                    previousRetryConfig, ConfigurationService.NOTIFICATION_RETRY_SECONDS);
        }
    }

    @Test
    void hardCase5_SmsOutageDoesNotAffectCompletedPaymentAndExhaustsThreeRetries() throws Exception {
        previousRetryConfig = configurationService.getString(ConfigurationService.NOTIFICATION_RETRY_SECONDS);
        jdbcTemplate.update("UPDATE configuration SET value = '0,0,0' WHERE config_key = ?",
                ConfigurationService.NOTIFICATION_RETRY_SECONDS);
        smsSender.setSimulatedOutage(true);

        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String phoneDigits = (UUID.randomUUID().toString().replaceAll("[^0-9]", "") + "12345678")
                .substring(0, 8);
        Customer customer = walletService.createCustomerAccount(
                "Hard Case 5 Customer", "010" + phoneDigits,
                "hardcase5-" + suffix + "@paylink.test",
                "$2a$10$sHIeP.ArZBwvJvDmFIviBONf7Vz5y2GFvIg4hdBeJCCb3.rIy3HLC",
                PreferredLanguage.EN
        );
        walletService.topUpByCard(customer.getId(),
                new CardTopUpRequest(new BigDecimal("500.00"), "4111111111111111", false));

        Long billerId = jdbcTemplate.queryForObject(
                "SELECT id FROM biller WHERE code = 'ELECTROCO'", Long.class);
        Long serviceId = jdbcTemplate.queryForObject(
                "SELECT id FROM service WHERE biller_id = ?", Long.class, billerId);
        when(billerGatewayService.inquire(any())).thenReturn(new BillerInquiryResponse(
                "ELECTROCO", "123456789", "Hard Case 5 Customer", new BigDecimal("350.00"),
                "EGP", "2026-12", "UNPAID", "{\"status\":\"unpaid\"}"
        ));
        when(billerGatewayService.pay(any(BillerPaymentRequest.class))).thenAnswer(invocation -> {
            BillerPaymentRequest request = invocation.getArgument(0);
            return new BillerPaymentResponse("ELECTROCO", request.paymentReference(), "EC-HC5-1",
                    BillerResult.SUCCESS, null, null, "{\"status\":\"paid\"}", Instant.now());
        });

        BillInquiryResponse inquiry = paymentService.createInquiry(customer.getId(), new CreateInquiryRequest(
                billerId, serviceId, Map.of("meterNumber", "123456789"), null
        ));
        PaymentResponse paymentResponse = paymentService.pay(
                customer.getId(), "hard-case-5-" + suffix, new CreatePaymentRequest(inquiry.inquiryId(), null)
        );

        assertThat(paymentResponse.state()).isEqualTo(PaymentStatus.COMPLETED);
        Payment completedPayment = paymentRepository.findByReference(paymentResponse.reference()).orElseThrow();
        assertThat(completedPayment.getState()).isEqualTo(PaymentStatus.COMPLETED);

        List<Notification> notifications = awaitNotifications(customer.getId(), 2);
        Notification sms = channel(notifications, Channel.SMS);
        Notification push = channel(notifications, Channel.PUSH);

        assertThat(push.getStatus()).isEqualTo(DeliveryStatus.DELIVERED);
        assertThat(sms.getStatus()).isEqualTo(DeliveryStatus.PENDING);
        assertThat(sms.getRetryCount()).isZero();

        for (int retry = 1; retry <= 3; retry++) {
            jdbcTemplate.update("UPDATE notification SET next_retry_at = CURRENT_TIMESTAMP - INTERVAL '1 second' "
                    + "WHERE id = ?", sms.getId());
            notificationService.retryFailedDeliveries();
            sms = notificationRepository.findById(sms.getId()).orElseThrow();
            assertThat(sms.getRetryCount()).isEqualTo(retry);
        }

        assertThat(sms.getStatus()).isEqualTo(DeliveryStatus.UNDELIVERED);
        assertThat(sms.getRetryCount()).isEqualTo(3);
        assertThat(sms.getNextRetryAt()).isNull();
        assertThat(paymentRepository.findByReference(paymentResponse.reference()).orElseThrow().getState())
                .isEqualTo(PaymentStatus.COMPLETED);
        assertThat(notificationRepository.findByUserIdOrderByCreatedAtDesc(customer.getId()))
                .filteredOn(n -> n.getChannel() == Channel.PUSH)
                .allMatch(n -> n.getStatus() == DeliveryStatus.DELIVERED);
    }

    private List<Notification> awaitNotifications(Long userId, int expectedCount) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        List<Notification> result;
        do {
            result = notificationRepository.findByUserIdOrderByCreatedAtDesc(userId);
            if (result.size() >= expectedCount) {
                return result;
            }
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        return result;
    }

    private Notification channel(List<Notification> notifications, Channel channel) {
        return notifications.stream().filter(n -> n.getChannel() == channel).findFirst().orElseThrow();
    }
}
