package com.paylink.integration.service;

import com.paylink.biller.model.Biller;
import com.paylink.biller.repository.BillerRepository;
import com.paylink.common.event.BillerResultReceived;
import com.paylink.common.event.DomainEventPublisher;
import com.paylink.common.exception.BillerIntegrationException;
import com.paylink.common.exception.InvalidRequestException;
import com.paylink.common.exception.ResourceNotFoundException;
import com.paylink.common.model.BillerResult;
import com.paylink.payment.service.BillerResultEventListener;
import com.paylink.payment.service.PaymentService;
import com.paylink.integration.adapter.BillerAdapter;
import com.paylink.integration.dto.BillerInquiryRequest;
import com.paylink.integration.dto.BillerInquiryResponse;
import com.paylink.integration.dto.BillerPaymentRequest;
import com.paylink.integration.dto.BillerPaymentResponse;
import com.paylink.integration.dto.CallbackAckResponse;
import com.paylink.integration.dto.SettlementRecord;
import com.paylink.integration.exception.InvalidCallbackSignatureException;
import com.paylink.integration.factory.BillerAdapterFactory;
import com.paylink.integration.model.BillerCallback;
import com.paylink.integration.model.CallbackProcessingStatus;
import com.paylink.integration.repository.BillerCallbackRepository;
import com.paylink.integration.util.HmacSignatureVerifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BillerGatewayServiceTest {

    private static final String SHARED_SECRET = "dev-only-topupnet-local-secret";
    private static final Long TOPUPNET_BILLER_ID = 3L;

    @Mock
    private BillerAdapterFactory adapterFactory;

    @Mock
    private BillerAdapter billerAdapter;

    @Mock
    private BillerCallbackRepository callbackRepository;

    @Mock
    private BillerRepository billerRepository;

    @Mock
    private DomainEventPublisher domainEventPublisher;

    private HmacSignatureVerifier hmacSignatureVerifier;
    private BillerGatewayService gatewayService;

    @BeforeEach
    void setUp() {
        hmacSignatureVerifier = new HmacSignatureVerifier();
        gatewayService = new BillerGatewayService(
                adapterFactory,
                callbackRepository,
                billerRepository,
                domainEventPublisher,
                hmacSignatureVerifier,
                new ObjectMapper(),
                SHARED_SECRET
        );
    }

    @Test
    void pay_DelegatesToAdapterFromFactory() {
        BillerPaymentRequest req = new BillerPaymentRequest(
                "ELECTROCO", "PAY-1", new BigDecimal("350.00"), "EGP", Map.of("meterNumber", "10000001")
        );
        BillerPaymentResponse expected = new BillerPaymentResponse(
                "ELECTROCO", "PAY-1", "ELC-000001", BillerResult.SUCCESS, null, null, "{}", Instant.now()
        );
        when(adapterFactory.getAdapter("ELECTROCO")).thenReturn(billerAdapter);
        when(billerAdapter.pay(req)).thenReturn(expected);

        BillerPaymentResponse actual = gatewayService.pay(req);

        assertThat(actual).isEqualTo(expected);
        verify(adapterFactory).getAdapter("ELECTROCO");
    }

    @Test
    void pay_WhenAdapterThrowsTimeoutException_NormalizesCleanlyToBillerResultTimeout() {
        BillerPaymentRequest req = new BillerPaymentRequest(
                "ELECTROCO", "PAY-TO-1", new BigDecimal("350.00"), "EGP", Map.of("meterNumber", "10000001")
        );
        when(adapterFactory.getAdapter("ELECTROCO")).thenReturn(billerAdapter);
        when(billerAdapter.pay(req)).thenThrow(BillerIntegrationException.timeout("Read timed out after 10s"));

        BillerPaymentResponse actual = gatewayService.pay(req);

        assertThat(actual.result()).isEqualTo(BillerResult.TIMEOUT);
        assertThat(actual.errorCode()).isEqualTo("BILLER_TIMEOUT");
        assertThat(actual.paymentReference()).isEqualTo("PAY-TO-1");
    }

    @Test
    void pay_WhenAdapterThrowsUnexpectedFailureWithSecret_NormalizesAndMasksCredentials() {
        BillerPaymentRequest req = new BillerPaymentRequest(
                "AQUACO", "PAY-ERR-1", new BigDecimal("200.00"), "EGP", Map.of("subscriberNumber", "WTR-100001")
        );
        when(adapterFactory.getAdapter("AQUACO")).thenReturn(billerAdapter);
        when(billerAdapter.pay(req)).thenThrow(
                new BillerIntegrationException("Gateway error with Authorization: Bearer secret-gw-token-888")
        );

        BillerPaymentResponse actual = gatewayService.pay(req);

        assertThat(actual.result()).isEqualTo(BillerResult.FAILED);
        assertThat(actual.failureReason()).doesNotContain("secret-gw-token-888");
        if (actual.sanitizedRawResponse() != null) {
            assertThat(actual.sanitizedRawResponse()).doesNotContain("secret-gw-token-888");
        }
    }

    @Test
    void gatewayDelegatesInquireQueryStatusAndSettlementParsingViaFactory() {
        BillerInquiryRequest inquiryReq = new BillerInquiryRequest("AQUACO", Map.of("subscriberNumber", "WTR-1"));
        BillerInquiryResponse inquiryResp = new BillerInquiryResponse(
                "AQUACO", "WTR-1", "Hassan", new BigDecimal("200.00"), "EGP", "2026-12", "OPEN", "<xml/>"
        );
        BillerPaymentResponse statusResp = new BillerPaymentResponse(
                "AQUACO", "PAY-AQ-1", "AQC-1", BillerResult.SUCCESS, null, null, "<xml/>", Instant.now()
        );
        List<SettlementRecord> records = List.of(new SettlementRecord(
                "AQUACO", "PAY-AQ-1", "AQC-1", new BigDecimal("200.00"), "EGP", BillerResult.SUCCESS, Instant.now()
        ));

        when(adapterFactory.getAdapter("AQUACO")).thenReturn(billerAdapter);
        when(billerAdapter.inquire(inquiryReq)).thenReturn(inquiryResp);
        when(billerAdapter.queryStatus("PAY-AQ-1")).thenReturn(statusResp);
        when(billerAdapter.parseSettlementFile("<xml/>")).thenReturn(records);

        assertThat(gatewayService.inquire(inquiryReq)).isEqualTo(inquiryResp);
        assertThat(gatewayService.queryStatus("AQUACO", "PAY-AQ-1")).isEqualTo(statusResp);
        assertThat(gatewayService.parseSettlementFile("AQUACO", "<xml/>")).isEqualTo(records);
    }

    @Test
    void processTopUpNetCallback_ValidSuccessSignature_PersistsProcessedAndEmitsEvent() {
        byte[] rawBody = sampleCallbackJson("TUN-EVT-000001", "PAY-TUN-001", "success");
        String signature = hmacSignatureVerifier.computeHmacSha256Hex(rawBody, SHARED_SECRET);
        stubTopUpNetBiller();
        when(callbackRepository.existsByBillerIdAndExternalEventIdAndProcessingStatus(
                TOPUPNET_BILLER_ID, "TUN-EVT-000001", CallbackProcessingStatus.PROCESSED
        )).thenReturn(false);
        when(callbackRepository.existsByBillerIdAndCallbackReferenceAndPayloadHashAndProcessingStatus(
                eq(TOPUPNET_BILLER_ID), eq("PAY-TUN-001"), any(), eq(CallbackProcessingStatus.PROCESSED)
        )).thenReturn(false);
        when(callbackRepository.save(any(BillerCallback.class))).thenAnswer(inv -> inv.getArgument(0));

        CallbackAckResponse ack = gatewayService.processTopUpNetCallback(rawBody, signature);

        assertThat(ack.status()).isEqualTo("PROCESSED");
        assertThat(ack.eventId()).isEqualTo("TUN-EVT-000001");
        assertThat(ack.reference()).isEqualTo("PAY-TUN-001");

        ArgumentCaptor<BillerCallback> callbackCaptor = ArgumentCaptor.forClass(BillerCallback.class);
        verify(callbackRepository).save(callbackCaptor.capture());
        assertThat(callbackCaptor.getValue().getProcessingStatus()).isEqualTo(CallbackProcessingStatus.PROCESSED);
        assertThat(callbackCaptor.getValue().getBillerId()).isEqualTo(TOPUPNET_BILLER_ID);
        assertThat(callbackCaptor.getValue().getExternalEventId()).isEqualTo("TUN-EVT-000001");

        ArgumentCaptor<BillerResultReceived> eventCaptor = ArgumentCaptor.forClass(BillerResultReceived.class);
        verify(domainEventPublisher).publish(eventCaptor.capture());
        BillerResultReceived emitted = eventCaptor.getValue();
        assertThat(emitted.billerCode()).isEqualTo("TOPUPNET");
        assertThat(emitted.paymentReference()).isEqualTo("PAY-TUN-001");
        assertThat(emitted.billerReference()).isEqualTo("TUN-000001");
        assertThat(emitted.result()).isEqualTo(BillerResult.SUCCESS);
        assertThat(emitted.amount()).isEqualTo(new BigDecimal("50.00"));
        assertThat(emitted.failureReason()).isNull();
    }

    @Test
    void processTopUpNetCallback_ValidFailedSignature_EmitsFailedEventWithCustomerReason() {
        byte[] rawBody = sampleCallbackJson("TUN-EVT-000002", "PAY-TUN-002", "failed");
        String signature = hmacSignatureVerifier.computeHmacSha256Hex(rawBody, SHARED_SECRET);
        stubTopUpNetBiller();
        when(callbackRepository.existsByBillerIdAndExternalEventIdAndProcessingStatus(
                TOPUPNET_BILLER_ID, "TUN-EVT-000002", CallbackProcessingStatus.PROCESSED
        )).thenReturn(false);
        when(callbackRepository.existsByBillerIdAndCallbackReferenceAndPayloadHashAndProcessingStatus(
                eq(TOPUPNET_BILLER_ID), eq("PAY-TUN-002"), any(), eq(CallbackProcessingStatus.PROCESSED)
        )).thenReturn(false);
        when(callbackRepository.save(any(BillerCallback.class))).thenAnswer(inv -> inv.getArgument(0));

        CallbackAckResponse ack = gatewayService.processTopUpNetCallback(rawBody, signature);

        assertThat(ack.status()).isEqualTo("PROCESSED");
        ArgumentCaptor<BillerResultReceived> eventCaptor = ArgumentCaptor.forClass(BillerResultReceived.class);
        verify(domainEventPublisher).publish(eventCaptor.capture());
        assertThat(eventCaptor.getValue().result()).isEqualTo(BillerResult.FAILED);
        assertThat(eventCaptor.getValue().failureReason()).isNotBlank();
    }

    @Test
    void processTopUpNetCallback_InvalidSignature_PersistsInvalidSignatureAndThrows401WithoutEvent() {
        byte[] rawBody = sampleCallbackJson("TUN-EVT-000003", "PAY-TUN-003", "success");
        stubTopUpNetBiller();
        when(callbackRepository.save(any(BillerCallback.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThatThrownBy(() -> gatewayService.processTopUpNetCallback(rawBody, "deadbeef-bad-signature"))
                .isInstanceOf(InvalidCallbackSignatureException.class);

        ArgumentCaptor<BillerCallback> callbackCaptor = ArgumentCaptor.forClass(BillerCallback.class);
        verify(callbackRepository).save(callbackCaptor.capture());
        assertThat(callbackCaptor.getValue().getProcessingStatus())
                .isEqualTo(CallbackProcessingStatus.INVALID_SIGNATURE);
        verify(domainEventPublisher, never()).publish(any(BillerResultReceived.class));
    }

    @Test
    void processTopUpNetCallback_MissingSignatureHeader_PersistsInvalidSignatureAndThrows401() {
        byte[] rawBody = sampleCallbackJson("TUN-EVT-000004", "PAY-TUN-004", "success");
        stubTopUpNetBiller();
        when(callbackRepository.save(any(BillerCallback.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThatThrownBy(() -> gatewayService.processTopUpNetCallback(rawBody, null))
                .isInstanceOf(InvalidCallbackSignatureException.class);

        verify(domainEventPublisher, never()).publish(any(BillerResultReceived.class));
    }

    @Test
    void processTopUpNetCallback_DuplicateEventId_PersistsDuplicateIgnoredAndReturns200AckWithoutReEmitting() {
        byte[] rawBody = sampleCallbackJson("TUN-EVT-000001", "PAY-TUN-001", "success");
        String signature = hmacSignatureVerifier.computeHmacSha256Hex(rawBody, SHARED_SECRET);
        stubTopUpNetBiller();
        when(callbackRepository.existsByBillerIdAndExternalEventIdAndProcessingStatus(
                TOPUPNET_BILLER_ID, "TUN-EVT-000001", CallbackProcessingStatus.PROCESSED
        )).thenReturn(true);
        when(callbackRepository.save(any(BillerCallback.class))).thenAnswer(inv -> inv.getArgument(0));

        CallbackAckResponse ack = gatewayService.processTopUpNetCallback(rawBody, signature);

        assertThat(ack.status()).isEqualTo("DUPLICATE_IGNORED");
        ArgumentCaptor<BillerCallback> callbackCaptor = ArgumentCaptor.forClass(BillerCallback.class);
        verify(callbackRepository).save(callbackCaptor.capture());
        assertThat(callbackCaptor.getValue().getProcessingStatus())
                .isEqualTo(CallbackProcessingStatus.DUPLICATE_IGNORED);
        verify(domainEventPublisher, never()).publish(any(BillerResultReceived.class));
    }

    @Test
    void processTopUpNetCallback_DuplicateByPayloadHashWithoutEventId_IgnoredIdempotently() {
        byte[] rawBody = """
                {
                  "reference": "PAY-TUN-NO-EVT",
                  "billerReference": "TUN-000009",
                  "amount": "50.00",
                  "currency": "EGP",
                  "status": "success"
                }
                """.getBytes(StandardCharsets.UTF_8);
        String signature = hmacSignatureVerifier.computeHmacSha256Hex(rawBody, SHARED_SECRET);
        stubTopUpNetBiller();
        when(callbackRepository.existsByBillerIdAndCallbackReferenceAndPayloadHashAndProcessingStatus(
                eq(TOPUPNET_BILLER_ID), eq("PAY-TUN-NO-EVT"), any(), eq(CallbackProcessingStatus.PROCESSED)
        )).thenReturn(true);
        when(callbackRepository.save(any(BillerCallback.class))).thenAnswer(inv -> inv.getArgument(0));

        CallbackAckResponse ack = gatewayService.processTopUpNetCallback(rawBody, signature);

        assertThat(ack.status()).isEqualTo("DUPLICATE_IGNORED");
        verify(domainEventPublisher, never()).publish(any(BillerResultReceived.class));
    }

    @Test
    void processTopUpNetCallback_ConcurrentDuplicateDeliveries_EmitsEventOnlyOnceAndIgnoresSecond() throws Exception {
        byte[] rawBody = sampleCallbackJson("TUN-EVT-CONC-1", "PAY-TUN-CONC-1", "success");
        String signature = hmacSignatureVerifier.computeHmacSha256Hex(rawBody, SHARED_SECRET);
        stubTopUpNetBiller();

        List<BillerCallback> persisted = new CopyOnWriteArrayList<>();
        CountDownLatch bothCheckedExists = new CountDownLatch(2);

        when(callbackRepository.existsByBillerIdAndExternalEventIdAndProcessingStatus(
                TOPUPNET_BILLER_ID, "TUN-EVT-CONC-1", CallbackProcessingStatus.PROCESSED
        )).thenAnswer(inv -> {
            boolean exists = persisted.stream().anyMatch(c ->
                    "TUN-EVT-CONC-1".equals(c.getExternalEventId())
                            && c.getProcessingStatus() == CallbackProcessingStatus.PROCESSED);
            bothCheckedExists.countDown();
            bothCheckedExists.await(300, TimeUnit.MILLISECONDS);
            return exists;
        });
        when(callbackRepository.existsByBillerIdAndCallbackReferenceAndPayloadHashAndProcessingStatus(
                eq(TOPUPNET_BILLER_ID), eq("PAY-TUN-CONC-1"), any(), eq(CallbackProcessingStatus.PROCESSED)
        )).thenAnswer(inv -> persisted.stream().anyMatch(c ->
                "PAY-TUN-CONC-1".equals(c.getCallbackReference())
                        && c.getProcessingStatus() == CallbackProcessingStatus.PROCESSED));
        when(callbackRepository.save(any(BillerCallback.class))).thenAnswer(inv -> {
            BillerCallback saved = inv.getArgument(0);
            persisted.add(saved);
            return saved;
        });

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch startGate = new CountDownLatch(1);
            Future<CallbackAckResponse> first = pool.submit(() -> {
                startGate.await(2, TimeUnit.SECONDS);
                return gatewayService.processTopUpNetCallback(rawBody, signature);
            });
            Future<CallbackAckResponse> second = pool.submit(() -> {
                startGate.await(2, TimeUnit.SECONDS);
                return gatewayService.processTopUpNetCallback(rawBody, signature);
            });
            startGate.countDown();

            List<String> statuses = List.of(
                    first.get(5, TimeUnit.SECONDS).status(),
                    second.get(5, TimeUnit.SECONDS).status()
            );

            assertThat(statuses).containsExactlyInAnyOrder("PROCESSED", "DUPLICATE_IGNORED");
            verify(domainEventPublisher, times(1)).publish(any(BillerResultReceived.class));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void gatewayNormalization_HandlesNullRequestsNullResponseRuntimeTimeoutsAndSecretMasking() {
        assertThatThrownBy(() -> gatewayService.inquire(null)).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> gatewayService.pay(null)).isInstanceOf(InvalidRequestException.class);

        BillerPaymentRequest req = new BillerPaymentRequest(
                "ELECTROCO", "PAY-NORM", new BigDecimal("50.00"), "EGP", Map.of("meterNumber", "1")
        );
        when(adapterFactory.getAdapter("ELECTROCO")).thenReturn(billerAdapter);

        // Adapter returns null -> BILLER_EMPTY_RESPONSE
        doReturn(null).when(billerAdapter).pay(req);
        BillerPaymentResponse emptyResp = gatewayService.pay(req);
        assertThat(emptyResp.result()).isEqualTo(BillerResult.FAILED);
        assertThat(emptyResp.errorCode()).isEqualTo("BILLER_EMPTY_RESPONSE");

        // Adapter throws RuntimeException wrapping SocketTimeoutException -> TIMEOUT
        doThrow(new RuntimeException("wrapper", new SocketTimeoutException("read timeout")))
                .when(billerAdapter).pay(req);
        BillerPaymentResponse sockTimeout = gatewayService.pay(req);
        assertThat(sockTimeout.result()).isEqualTo(BillerResult.TIMEOUT);
        assertThat(sockTimeout.errorCode()).isEqualTo("BILLER_TIMEOUT");

        // Adapter throws RuntimeException wrapping TimeoutException -> TIMEOUT
        doThrow(new RuntimeException("wrapper", new TimeoutException("timed out")))
                .when(billerAdapter).pay(req);
        assertThat(gatewayService.pay(req).result()).isEqualTo(BillerResult.TIMEOUT);

        // Unexpected RuntimeException leaking shared secret -> FAILED with secret masked
        doThrow(new RuntimeException("Crash with secret " + SHARED_SECRET + " and Bearer top-secret-jwt"))
                .when(billerAdapter).pay(req);
        BillerPaymentResponse maskedErr = gatewayService.pay(req);
        assertThat(maskedErr.result()).isEqualTo(BillerResult.FAILED);
        assertThat(maskedErr.errorCode()).isEqualTo("BILLER_INTEGRATION_ERROR");
        assertThat(maskedErr.sanitizedRawResponse())
                .doesNotContain(SHARED_SECRET)
                .doesNotContain("top-secret-jwt")
                .contains("***MASKED***");

        // Domain InvalidRequestException / ResourceNotFoundException propagate untouched
        doThrow(new InvalidRequestException("bad meter")).when(billerAdapter).pay(req);
        assertThatThrownBy(() -> gatewayService.pay(req)).isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void processTopUpNetCallback_OptionalFieldsMissingAndUnknownPaymentReference_HandledWithout500() {
        byte[] minimalBody = "{\"reference\":\"PAY-UNKNOWN-999\",\"status\":\"success\",\"timestamp\":\"not-iso\"}"
                .getBytes(StandardCharsets.UTF_8);
        String sig = hmacSignatureVerifier.computeHmacSha256Hex(minimalBody, SHARED_SECRET);
        stubTopUpNetBiller();
        when(callbackRepository.existsByBillerIdAndCallbackReferenceAndPayloadHashAndProcessingStatus(
                eq(TOPUPNET_BILLER_ID), eq("PAY-UNKNOWN-999"), any(), eq(CallbackProcessingStatus.PROCESSED)
        )).thenReturn(false);
        when(callbackRepository.existsByBillerIdAndCallbackReferenceAndProcessingStatus(
                TOPUPNET_BILLER_ID, "PAY-UNKNOWN-999", CallbackProcessingStatus.PROCESSED
        )).thenReturn(false);
        when(callbackRepository.save(any(BillerCallback.class))).thenAnswer(inv -> inv.getArgument(0));

        CallbackAckResponse ack = gatewayService.processTopUpNetCallback(minimalBody, sig);
        assertThat(ack.status()).isEqualTo("PROCESSED");

        ArgumentCaptor<BillerResultReceived> captor = ArgumentCaptor.forClass(BillerResultReceived.class);
        verify(domainEventPublisher).publish(captor.capture());
        BillerResultReceived emitted = captor.getValue();
        assertThat(emitted.currency()).isEqualTo("EGP");
        assertThat(emitted.amount()).isNull();

        // Unknown payment reference handled cleanly by BillerResultEventListener without throwing 500
        PaymentService mockPaymentService = mock(PaymentService.class);
        when(mockPaymentService.resolveFromCallbackOrRecon(
                eq("PAY-UNKNOWN-999"), eq(BillerResult.SUCCESS), any(), any(), any()
        )).thenThrow(new ResourceNotFoundException("Payment not found: PAY-UNKNOWN-999"));
        BillerResultEventListener listener = new BillerResultEventListener(mockPaymentService);

        assertThatCode(() -> listener.onBillerResultReceived(emitted)).doesNotThrowAnyException();
        assertThatCode(() -> listener.onBillerResultReceived(null)).doesNotThrowAnyException();
    }

    private void stubTopUpNetBiller() {
        Biller topUpNet = Biller.builder()
                .id(TOPUPNET_BILLER_ID)
                .code("TOPUPNET")
                .name("TopUpNet")
                .build();
        when(billerRepository.findByCodeIgnoreCase("TOPUPNET")).thenReturn(Optional.of(topUpNet));
    }

    private byte[] sampleCallbackJson(String eventId, String ref, String status) {
        String json = """
                {
                  "eventId": "%s",
                  "reference": "%s",
                  "billerReference": "TUN-000001",
                  "mobileNumber": "01012345678",
                  "amount": "50.00",
                  "currency": "EGP",
                  "status": "%s",
                  "timestamp": "2026-12-16T18:20:00Z"
                }
                """.formatted(eventId, ref, status);
        return json.getBytes(StandardCharsets.UTF_8);
    }
}
