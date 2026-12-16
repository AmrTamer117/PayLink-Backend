package com.paylink.integration.service;

import com.paylink.biller.model.Biller;
import com.paylink.biller.repository.BillerRepository;
import com.paylink.common.event.BillerResultReceived;
import com.paylink.common.event.DomainEventPublisher;
import com.paylink.common.exception.InvalidRequestException;
import com.paylink.common.exception.ResourceNotFoundException;
import com.paylink.common.model.BillerResult;
import com.paylink.integration.adapter.TopUpNetAdapter;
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
import com.paylink.integration.util.SensitiveDataMasker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
public class BillerGatewayService {

    private static final int MONEY_SCALE = 2;

    private final BillerAdapterFactory adapterFactory;
    private final BillerCallbackRepository callbackRepository;
    private final BillerRepository billerRepository;
    private final DomainEventPublisher domainEventPublisher;
    private final HmacSignatureVerifier hmacSignatureVerifier;
    private final ObjectMapper objectMapper;
    private final String topUpNetSharedSecret;

    public BillerGatewayService(
            BillerAdapterFactory adapterFactory,
            BillerCallbackRepository callbackRepository,
            BillerRepository billerRepository,
            DomainEventPublisher domainEventPublisher,
            HmacSignatureVerifier hmacSignatureVerifier,
            ObjectMapper objectMapper,
            @Value("${paylink.billers.topupnet.shared-secret:dev-only-topupnet-local-secret}")
            String topUpNetSharedSecret
    ) {
        this.adapterFactory = adapterFactory;
        this.callbackRepository = callbackRepository;
        this.billerRepository = billerRepository;
        this.domainEventPublisher = domainEventPublisher;
        this.hmacSignatureVerifier = hmacSignatureVerifier;
        this.objectMapper = objectMapper;
        this.topUpNetSharedSecret = topUpNetSharedSecret;
    }

    public BillerInquiryResponse inquire(BillerInquiryRequest request) {
        if (request == null) {
            throw new InvalidRequestException("Biller inquiry request is required");
        }
        return adapterFactory.getAdapter(request.billerCode()).inquire(request);
    }

    public BillerPaymentResponse pay(BillerPaymentRequest request) {
        if (request == null) {
            throw new InvalidRequestException("Biller payment request is required");
        }
        return adapterFactory.getAdapter(request.billerCode()).pay(request);
    }

    public BillerPaymentResponse queryStatus(String billerCode, String paymentReference) {
        return adapterFactory.getAdapter(billerCode).queryStatus(paymentReference);
    }

    public List<SettlementRecord> parseSettlementFile(String billerCode, String rawContent) {
        return adapterFactory.getAdapter(billerCode).parseSettlementFile(rawContent);
    }

    @Transactional(noRollbackFor = InvalidCallbackSignatureException.class)
    public CallbackAckResponse processTopUpNetCallback(byte[] rawBody, String signatureHeader) {
        byte[] safeBody = (rawBody != null) ? rawBody : new byte[0];
        String rawText = new String(safeBody, StandardCharsets.UTF_8);
        String sanitizedRaw = SensitiveDataMasker.mask(rawText, topUpNetSharedSecret);
        String payloadHash = hmacSignatureVerifier.sha256Hex(safeBody);

        Biller topUpNet = billerRepository.findByCodeIgnoreCase(TopUpNetAdapter.BILLER_CODE)
                .orElseThrow(() -> new ResourceNotFoundException("Biller not found: " + TopUpNetAdapter.BILLER_CODE));

        JsonNode parsedNode = tryParseJson(rawText);
        Map<String, Object> sanitizedMap = toSanitizedPayloadMap(sanitizedRaw);
        String eventId = extractString(parsedNode, "eventId");
        String reference = extractString(parsedNode, "reference");

        if (!hmacSignatureVerifier.verify(safeBody, topUpNetSharedSecret, signatureHeader)) {
            log.warn("Rejected TopUpNet callback with invalid HMAC signature (ref={}, eventId={})",
                    reference, eventId);
            persistCallback(
                    topUpNet.getId(),
                    eventId,
                    reference != null ? reference : "UNKNOWN",
                    payloadHash,
                    sanitizedMap,
                    CallbackProcessingStatus.INVALID_SIGNATURE
            );
            throw new InvalidCallbackSignatureException("Invalid TopUpNet callback signature");
        }

        if (parsedNode == null || reference == null) {
            throw new InvalidRequestException("TopUpNet callback must be valid JSON containing a non-blank reference");
        }

        boolean duplicate = isDuplicateCallback(topUpNet.getId(), eventId, reference, payloadHash);
        if (duplicate) {
            log.info("Duplicate TopUpNet callback ignored (ref={}, eventId={})", reference, eventId);
            persistCallback(
                    topUpNet.getId(),
                    eventId,
                    reference,
                    payloadHash,
                    sanitizedMap,
                    CallbackProcessingStatus.DUPLICATE_IGNORED
            );
            return new CallbackAckResponse(
                    CallbackProcessingStatus.DUPLICATE_IGNORED.name(),
                    eventId,
                    reference,
                    "Duplicate callback already processed and ignored"
            );
        }

        String rawStatus = extractString(parsedNode, "status");
        BillerResult billerResult = mapCallbackOutcome(rawStatus);
        String billerReference = extractString(parsedNode, "billerReference");
        BigDecimal amount = parseOptionalAmount(extractString(parsedNode, "amount"));
        String currency = extractString(parsedNode, "currency");
        if (currency == null) {
            currency = "EGP";
        }
        Instant occurredAt = parseInstantOrNow(extractString(parsedNode, "timestamp"));
        String failureReason = (billerResult == BillerResult.FAILED)
                ? "TopUpNet reported that the mobile top-up failed"
                : null;

        persistCallback(
                topUpNet.getId(),
                eventId,
                reference,
                payloadHash,
                sanitizedMap,
                CallbackProcessingStatus.PROCESSED
        );

        BillerResultReceived event = new BillerResultReceived(
                TopUpNetAdapter.BILLER_CODE,
                reference,
                billerReference,
                eventId,
                billerResult,
                amount,
                currency,
                failureReason,
                sanitizedRaw,
                occurredAt
        );
        domainEventPublisher.publish(event);

        log.info("Processed TopUpNet callback (ref={}, eventId={}, result={})", reference, eventId, billerResult);
        return new CallbackAckResponse(
                CallbackProcessingStatus.PROCESSED.name(),
                eventId,
                reference,
                "Callback processed successfully"
        );
    }

    private boolean isDuplicateCallback(Long billerId, String eventId, String reference, String payloadHash) {
        if (eventId != null && callbackRepository.existsByBillerIdAndExternalEventIdAndProcessingStatus(
                billerId, eventId, CallbackProcessingStatus.PROCESSED
        )) {
            return true;
        }
        return callbackRepository.existsByBillerIdAndCallbackReferenceAndPayloadHashAndProcessingStatus(
                billerId, reference, payloadHash, CallbackProcessingStatus.PROCESSED
        );
    }

    private BillerCallback persistCallback(
            Long billerId,
            String eventId,
            String reference,
            String payloadHash,
            Map<String, Object> payload,
            CallbackProcessingStatus status
    ) {
        Instant now = Instant.now();
        BillerCallback callback = BillerCallback.builder()
                .billerId(billerId)
                .externalEventId(eventId)
                .callbackReference(reference)
                .payloadHash(payloadHash)
                .payload(payload)
                .processingStatus(status)
                .receivedAt(now)
                .processedAt(now)
                .build();
        return callbackRepository.save(callback);
    }

    private BillerResult mapCallbackOutcome(String rawStatus) {
        if ("success".equalsIgnoreCase(rawStatus)) {
            return BillerResult.SUCCESS;
        }
        if ("failed".equalsIgnoreCase(rawStatus)) {
            return BillerResult.FAILED;
        }
        throw new InvalidRequestException("Unsupported TopUpNet callback status: " + rawStatus);
    }

    private JsonNode tryParseJson(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(rawText);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private Map<String, Object> toSanitizedPayloadMap(String sanitizedRaw) {
        if (sanitizedRaw == null || sanitizedRaw.isBlank()) {
            return Map.of("raw", "");
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(
                    sanitizedRaw, new TypeReference<LinkedHashMap<String, Object>>() { }
            );
            return parsed != null ? parsed : Map.of("raw", sanitizedRaw);
        } catch (RuntimeException ex) {
            return Map.of("raw", sanitizedRaw);
        }
    }

    private String extractString(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field)) {
            return null;
        }
        String value = node.get(field).asString();
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private BigDecimal parseOptionalAmount(String rawAmount) {
        if (rawAmount == null || rawAmount.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(rawAmount).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        } catch (NumberFormatException ex) {
            throw new InvalidRequestException("Invalid decimal amount in TopUpNet callback: " + rawAmount);
        }
    }

    private Instant parseInstantOrNow(String raw) {
        if (raw == null || raw.isBlank()) {
            return Instant.now();
        }
        try {
            return Instant.parse(raw);
        } catch (RuntimeException ex) {
            return Instant.now();
        }
    }
}
