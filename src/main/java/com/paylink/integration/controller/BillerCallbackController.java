package com.paylink.integration.controller;

import com.paylink.biller.repository.BillerRepository;
import com.paylink.integration.adapter.CredentialMasker;
import com.paylink.integration.config.BillerIntegrationSettings;
import com.paylink.integration.dto.CallbackAcknowledgement;
import com.paylink.integration.dto.CallbackPayload;
import com.paylink.integration.security.HmacSignatureVerifier;
import com.paylink.integration.service.BillerPaymentStateService;
import com.paylink.integration.service.BillerStatusNormalizer;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.json.BasicJsonParser;
import org.springframework.boot.json.JsonParseException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/integrations/callbacks")
@RequiredArgsConstructor
public class BillerCallbackController {

    private static final int MAX_CALLBACK_BYTES = 65_536;
    private static final int MAX_MESSAGE_LENGTH = 500;

    private final BillerRepository billerRepository;
    private final BillerIntegrationSettings integrationSettings;
    private final HmacSignatureVerifier signatureVerifier;
    private final BillerPaymentStateService paymentStateService;
    private final BasicJsonParser jsonParser = new BasicJsonParser();

    @PostMapping("/{billerCode}")
    public ResponseEntity<CallbackAcknowledgement> receiveCallback(
            @PathVariable String billerCode,
            @RequestHeader(value = "X-Biller-Signature", required = false) String signature,
            @RequestBody byte[] rawBody) {
        if (rawBody.length == 0 || rawBody.length > MAX_CALLBACK_BYTES) {
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE,
                    "Callback body is empty or exceeds 64 KB");
        }
        var biller = billerRepository.findByCodeIgnoreCase(billerCode)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Biller not found"));
        String callbackSecret;
        try {
            callbackSecret = integrationSettings.callbackSecret(biller.getCode());
        } catch (IllegalStateException exception) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE, "Biller callback is not configured");
        }
        if (!signatureVerifier.isValid(rawBody, callbackSecret, signature)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "Callback signature is invalid");
        }

        CallbackPayload payload = parsePayload(rawBody);
        validatePayload(payload);
        String safeMessage = CredentialMasker.mask(payload.message(), callbackSecret);
        CallbackPayload safePayload = new CallbackPayload(payload.eventId(),
                payload.paymentReference(), payload.status(), payload.billerReference(), safeMessage);
        CallbackAcknowledgement acknowledgement = paymentStateService.processCallback(
                biller.getCode(), safePayload, sha256(rawBody));
        HttpStatus status = acknowledgement.duplicate()
                ? HttpStatus.OK : HttpStatus.ACCEPTED;
        return ResponseEntity.status(status).body(acknowledgement);
    }

    private CallbackPayload parsePayload(byte[] rawBody) {
        try {
            String json = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(rawBody))
                    .toString();
            Map<String, Object> fields = jsonParser.parseMap(json);
            return new CallbackPayload(text(fields, "eventId"),
                    text(fields, "paymentReference"), text(fields, "status"),
                    text(fields, "billerReference"), text(fields, "message"));
        } catch (CharacterCodingException | JsonParseException exception) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Callback body must be valid UTF-8 JSON", exception);
        }
    }

    private String text(Map<String, Object> fields, String name) {
        Object value = fields.get(name);
        return value == null ? null : value.toString();
    }

    private void validatePayload(CallbackPayload payload) {
        if (payload.eventId() == null || payload.eventId().isBlank()
                || payload.eventId().length() > 100
                || payload.paymentReference() == null || payload.paymentReference().isBlank()
                || payload.paymentReference().length() > 64
                || payload.status() == null
                || (payload.billerReference() != null
                && payload.billerReference().length() > 100)
                || (payload.message() != null && payload.message().length() > MAX_MESSAGE_LENGTH)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Callback fields are missing or exceed their allowed lengths");
        }
        var result = BillerStatusNormalizer.normalize(payload.status());
        if (result == null || (result != com.paylink.common.model.BillerResult.SUCCESS
                && result != com.paylink.common.model.BillerResult.FAILED)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Callback status must be a final success or failure");
        }
    }

    private String sha256(byte[] payload) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(payload));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
