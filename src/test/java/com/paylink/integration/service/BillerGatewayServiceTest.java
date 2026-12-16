package com.paylink.integration.service;

import com.paylink.biller.model.Biller;
import com.paylink.biller.repository.BillerRepository;
import com.paylink.common.event.BillerResultReceived;
import com.paylink.common.event.DomainEventPublisher;
import com.paylink.common.model.BillerResult;
import com.paylink.integration.adapter.BillerAdapter;
import com.paylink.integration.dto.BillerPaymentRequest;
import com.paylink.integration.dto.BillerPaymentResponse;
import com.paylink.integration.dto.CallbackAckResponse;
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
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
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
