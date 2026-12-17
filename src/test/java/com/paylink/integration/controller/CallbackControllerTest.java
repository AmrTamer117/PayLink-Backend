package com.paylink.integration.controller;

import com.paylink.authentication.config.SecurityConfig;
import com.paylink.authentication.security.CustomUserDetailsService;
import com.paylink.authentication.security.JwtAuthenticationFilter;
import com.paylink.authentication.security.JwtTokenProvider;
import com.paylink.biller.model.Biller;
import com.paylink.biller.repository.BillerRepository;
import com.paylink.common.event.BillerResultReceived;
import com.paylink.common.event.DomainEventPublisher;
import com.paylink.common.exception.GlobalExceptionHandler;
import com.paylink.common.model.BillerResult;
import com.paylink.integration.factory.BillerAdapterFactory;
import com.paylink.integration.model.BillerCallback;
import com.paylink.integration.model.CallbackProcessingStatus;
import com.paylink.integration.repository.BillerCallbackRepository;
import com.paylink.integration.service.BillerGatewayService;
import com.paylink.integration.util.HmacSignatureVerifier;
import io.swagger.v3.oas.annotations.Operation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = CallbackController.class)
@Import({
        SecurityConfig.class,
        JwtAuthenticationFilter.class,
        GlobalExceptionHandler.class,
        BillerGatewayService.class,
        HmacSignatureVerifier.class
})
@TestPropertySource(properties = {
        "paylink.billers.topupnet.shared-secret=test-topupnet-hmac-secret"
})
class CallbackControllerTest {

    private static final String SHARED_SECRET = "test-topupnet-hmac-secret";
    private static final Long TOPUPNET_BILLER_ID = 3L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private HmacSignatureVerifier hmacSignatureVerifier;

    @MockitoBean
    private BillerAdapterFactory billerAdapterFactory;

    @MockitoBean
    private BillerCallbackRepository callbackRepository;

    @MockitoBean
    private BillerRepository billerRepository;

    @MockitoBean
    private DomainEventPublisher domainEventPublisher;

    @MockitoBean
    private JwtTokenProvider jwtTokenProvider;

    @MockitoBean
    private CustomUserDetailsService customUserDetailsService;

    private List<BillerCallback> persistedCallbacks;

    @BeforeEach
    void setUp() {
        persistedCallbacks = new CopyOnWriteArrayList<>();

        Biller topUpNet = Biller.builder()
                .id(TOPUPNET_BILLER_ID)
                .code("TOPUPNET")
                .name("TopUpNet")
                .build();
        lenient().when(billerRepository.findByCodeIgnoreCase("TOPUPNET")).thenReturn(Optional.of(topUpNet));

        lenient().when(callbackRepository.save(any(BillerCallback.class))).thenAnswer(inv -> {
            BillerCallback cb = inv.getArgument(0);
            persistedCallbacks.add(cb);
            return cb;
        });
        lenient().when(callbackRepository.existsByBillerIdAndExternalEventIdAndProcessingStatus(
                eq(TOPUPNET_BILLER_ID), any(), eq(CallbackProcessingStatus.PROCESSED)
        )).thenAnswer(inv -> {
            String eventId = inv.getArgument(1);
            return persistedCallbacks.stream().anyMatch(c ->
                    eventId != null
                            && eventId.equals(c.getExternalEventId())
                            && c.getProcessingStatus() == CallbackProcessingStatus.PROCESSED);
        });
        lenient().when(callbackRepository.existsByBillerIdAndCallbackReferenceAndPayloadHashAndProcessingStatus(
                eq(TOPUPNET_BILLER_ID), any(), any(), eq(CallbackProcessingStatus.PROCESSED)
        )).thenAnswer(inv -> {
            String ref = inv.getArgument(1);
            String hash = inv.getArgument(2);
            return persistedCallbacks.stream().anyMatch(c ->
                    ref.equals(c.getCallbackReference())
                            && hash.equals(c.getPayloadHash())
                            && c.getProcessingStatus() == CallbackProcessingStatus.PROCESSED);
        });
    }

    @Test
    void handleTopUpNetCallback_WithoutJwtBearerTokenAndValidSuccessHmac_Returns200PersistsAndEmitsOnce()
            throws Exception {
        String body = samplePayload("TUN-EVT-100", "PAY-TUN-100", "success");
        String sig = sign(body);

        // Intentionally NO Authorization header: SecurityConfig must permit /api/v1/callbacks/** without JWT.
        mockMvc.perform(post("/api/v1/callbacks/topupnet")
                        .header("X-TopUpNet-Signature", sig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PROCESSED"))
                .andExpect(jsonPath("$.eventId").value("TUN-EVT-100"))
                .andExpect(jsonPath("$.reference").value("PAY-TUN-100"));

        assertThat(persistedCallbacks).hasSize(1);
        assertThat(persistedCallbacks.get(0).getProcessingStatus()).isEqualTo(CallbackProcessingStatus.PROCESSED);

        ArgumentCaptor<BillerResultReceived> eventCaptor = ArgumentCaptor.forClass(BillerResultReceived.class);
        verify(domainEventPublisher, times(1)).publish(eventCaptor.capture());
        assertThat(eventCaptor.getValue().result()).isEqualTo(BillerResult.SUCCESS);
        assertThat(eventCaptor.getValue().amount()).isEqualTo(new BigDecimal("50.00"));
    }

    @Test
    void handleTopUpNetCallback_ValidFailedHmac_Returns200AndEmitsNormalizedFailedEvent() throws Exception {
        String body = samplePayload("TUN-EVT-101", "PAY-TUN-101", "failed");
        String sig = sign(body);

        mockMvc.perform(post("/api/v1/callbacks/topupnet")
                        .header("X-TopUpNet-Signature", sig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PROCESSED"));

        ArgumentCaptor<BillerResultReceived> eventCaptor = ArgumentCaptor.forClass(BillerResultReceived.class);
        verify(domainEventPublisher, times(1)).publish(eventCaptor.capture());
        assertThat(eventCaptor.getValue().result()).isEqualTo(BillerResult.FAILED);
        assertThat(eventCaptor.getValue().failureReason()).isNotBlank();
    }

    @Test
    void handleTopUpNetCallback_InvalidSignature_Returns401PersistsInvalidSignatureAndEmitsNoEvent()
            throws Exception {
        String body = samplePayload("TUN-EVT-102", "PAY-TUN-102", "success");

        mockMvc.perform(post("/api/v1/callbacks/topupnet")
                        .header("X-TopUpNet-Signature", "0".repeat(64))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("INVALID_SIGNATURE"));

        assertThat(persistedCallbacks).hasSize(1);
        assertThat(persistedCallbacks.get(0).getProcessingStatus())
                .isEqualTo(CallbackProcessingStatus.INVALID_SIGNATURE);
        verify(domainEventPublisher, never()).publish(any(BillerResultReceived.class));
    }

    @Test
    void handleTopUpNetCallback_MissingSignatureHeader_Returns401PersistsInvalidSignatureAndEmitsNoEvent()
            throws Exception {
        String body = samplePayload("TUN-EVT-103", "PAY-TUN-103", "success");

        mockMvc.perform(post("/api/v1/callbacks/topupnet")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("INVALID_SIGNATURE"));

        assertThat(persistedCallbacks).hasSize(1);
        assertThat(persistedCallbacks.get(0).getProcessingStatus())
                .isEqualTo(CallbackProcessingStatus.INVALID_SIGNATURE);
        verify(domainEventPublisher, never()).publish(any(BillerResultReceived.class));
    }

    @Test
    void handleTopUpNetCallback_UnsignedEmptyBody_Returns401InvalidSignature() throws Exception {
        mockMvc.perform(post("/api/v1/callbacks/topupnet")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("INVALID_SIGNATURE"));

        assertThat(persistedCallbacks).hasSize(1);
        assertThat(persistedCallbacks.get(0).getProcessingStatus())
                .isEqualTo(CallbackProcessingStatus.INVALID_SIGNATURE);
        verify(domainEventPublisher, never()).publish(any(BillerResultReceived.class));
    }

    @Test
    void handleTopUpNetCallback_DuplicateSentTwice_Returns200DuplicateIgnoredAndEmitsOnlyOnce() throws Exception {
        String body = samplePayload("TUN-EVT-104", "PAY-TUN-104", "success");
        String sig = sign(body);

        mockMvc.perform(post("/api/v1/callbacks/topupnet")
                        .header("X-TopUpNet-Signature", sig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PROCESSED"));

        mockMvc.perform(post("/api/v1/callbacks/topupnet")
                        .header("X-TopUpNet-Signature", sig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DUPLICATE_IGNORED"));

        assertThat(persistedCallbacks)
                .extracting(BillerCallback::getProcessingStatus)
                .containsExactly(CallbackProcessingStatus.PROCESSED, CallbackProcessingStatus.DUPLICATE_IGNORED);
        verify(domainEventPublisher, times(1)).publish(any(BillerResultReceived.class));
    }

    @Test
    void handleTopUpNetCallback_ConcurrentDuplicateHttpRequests_EmitsEventOnlyOnce() throws Exception {
        String body = samplePayload("TUN-EVT-105", "PAY-TUN-105", "success");
        String sig = sign(body);

        CountDownLatch bothChecked = new CountDownLatch(2);
        when(callbackRepository.existsByBillerIdAndExternalEventIdAndProcessingStatus(
                eq(TOPUPNET_BILLER_ID), eq("TUN-EVT-105"), eq(CallbackProcessingStatus.PROCESSED)
        )).thenAnswer(inv -> {
            boolean exists = persistedCallbacks.stream().anyMatch(c ->
                    "TUN-EVT-105".equals(c.getExternalEventId())
                            && c.getProcessingStatus() == CallbackProcessingStatus.PROCESSED);
            bothChecked.countDown();
            bothChecked.await(300, TimeUnit.MILLISECONDS);
            return exists;
        });

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch startGate = new CountDownLatch(1);
            Future<String> req1 = pool.submit(() -> {
                startGate.await(2, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/v1/callbacks/topupnet")
                                .header("X-TopUpNet-Signature", sig)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                        .andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString();
            });
            Future<String> req2 = pool.submit(() -> {
                startGate.await(2, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/v1/callbacks/topupnet")
                                .header("X-TopUpNet-Signature", sig)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                        .andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString();
            });
            startGate.countDown();

            String resp1 = req1.get(5, TimeUnit.SECONDS);
            String resp2 = req2.get(5, TimeUnit.SECONDS);

            assertThat(List.of(resp1, resp2)).anyMatch(s -> s.contains("\"PROCESSED\""));
            assertThat(List.of(resp1, resp2)).anyMatch(s -> s.contains("\"DUPLICATE_IGNORED\""));
            verify(domainEventPublisher, times(1)).publish(any(BillerResultReceived.class));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void lateConflictingCallbackAfterProcessed_Returns200StateMismatchAndDoesNotEmitEvent() throws Exception {
        String body = samplePayload("TUN-EVT-CONFLICT-2", "PAY-2026-0099", "failed");
        String sig = sign(body);

        when(callbackRepository.existsByBillerIdAndExternalEventIdAndProcessingStatus(
                TOPUPNET_BILLER_ID, "TUN-EVT-CONFLICT-2", CallbackProcessingStatus.PROCESSED
        )).thenReturn(false);
        when(callbackRepository.existsByBillerIdAndCallbackReferenceAndPayloadHashAndProcessingStatus(
                eq(TOPUPNET_BILLER_ID), eq("PAY-2026-0099"), any(), eq(CallbackProcessingStatus.PROCESSED)
        )).thenReturn(false);
        when(callbackRepository.existsByBillerIdAndCallbackReferenceAndProcessingStatus(
                TOPUPNET_BILLER_ID, "PAY-2026-0099", CallbackProcessingStatus.PROCESSED
        )).thenReturn(true);

        mockMvc.perform(post("/api/v1/callbacks/topupnet")
                        .header("X-TopUpNet-Signature", sig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("STATE_MISMATCH"))
                .andExpect(jsonPath("$.reference").value("PAY-2026-0099"));

        verify(domainEventPublisher, never()).publish(any(BillerResultReceived.class));
        ArgumentCaptor<BillerCallback> savedCaptor = ArgumentCaptor.forClass(BillerCallback.class);
        verify(callbackRepository).save(savedCaptor.capture());
        assertThat(savedCaptor.getValue().getProcessingStatus()).isEqualTo(CallbackProcessingStatus.STATE_MISMATCH);
    }

    @Test
    void callbackEndpoint_IsDocumentedWithOpenApiOperation() throws NoSuchMethodException {
        Method method = CallbackController.class.getMethod("handleTopUpNetCallback", byte[].class, String.class);
        Operation op = method.getAnnotation(Operation.class);
        assertThat(op).isNotNull();
        assertThat(op.summary()).isNotBlank();
    }

    @Test
    void handleTopUpNetCallback_BlankSignatureTamperedPayloadAndWrongSecret_Return401InvalidSignature()
            throws Exception {
        String body = samplePayload("TUN-EVT-200", "PAY-TUN-200", "success");
        String validSig = sign(body);

        // Blank signature header
        mockMvc.perform(post("/api/v1/callbacks/topupnet")
                        .header("X-TopUpNet-Signature", "   ")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("INVALID_SIGNATURE"));

        // Tampered payload (amount altered after signing)
        String tamperedBody = body.replace("\"50.00\"", "\"500.00\"");
        mockMvc.perform(post("/api/v1/callbacks/topupnet")
                        .header("X-TopUpNet-Signature", validSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(tamperedBody))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("INVALID_SIGNATURE"));

        // Signed with wrong secret
        String wrongSecretSig = hmacSignatureVerifier.computeHmacSha256Hex(
                body.getBytes(StandardCharsets.UTF_8), "completely-wrong-secret"
        );
        mockMvc.perform(post("/api/v1/callbacks/topupnet")
                        .header("X-TopUpNet-Signature", wrongSecretSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("INVALID_SIGNATURE"));

        assertThat(persistedCallbacks)
                .hasSize(3)
                .allSatisfy(cb -> assertThat(cb.getProcessingStatus())
                        .isEqualTo(CallbackProcessingStatus.INVALID_SIGNATURE));
        verify(domainEventPublisher, never()).publish(any(BillerResultReceived.class));
    }

    @Test
    void handleTopUpNetCallback_Sha256PrefixedValidSignatureAndInvalidPayloadFields_HandledCleanly()
            throws Exception {
        // sha256= prefixed valid signature succeeds
        String body = samplePayload("TUN-EVT-201", "PAY-TUN-201", "success");
        mockMvc.perform(post("/api/v1/callbacks/topupnet")
                        .header("X-TopUpNet-Signature", "sha256=" + sign(body))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PROCESSED"));

        // Valid HMAC but missing reference -> 400
        String missingRef = "{\"eventId\":\"E1\",\"status\":\"success\"}";
        mockMvc.perform(post("/api/v1/callbacks/topupnet")
                        .header("X-TopUpNet-Signature", sign(missingRef))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(missingRef))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_REQUEST"));

        // Valid HMAC but unsupported status -> 400
        String badStatus = samplePayload("TUN-EVT-202", "PAY-TUN-202", "pending");
        mockMvc.perform(post("/api/v1/callbacks/topupnet")
                        .header("X-TopUpNet-Signature", sign(badStatus))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(badStatus))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_REQUEST"));

        // Valid HMAC but invalid decimal amount -> 400
        String badAmount = samplePayload("TUN-EVT-203", "PAY-TUN-203", "success")
                .replace("\"50.00\"", "\"not-a-number\"");
        mockMvc.perform(post("/api/v1/callbacks/topupnet")
                        .header("X-TopUpNet-Signature", sign(badAmount))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(badAmount))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_REQUEST"));
    }

    private String sign(String body) {
        return hmacSignatureVerifier.computeHmacSha256Hex(body.getBytes(StandardCharsets.UTF_8), SHARED_SECRET);
    }

    private String samplePayload(String eventId, String ref, String status) {
        return """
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
    }
}
