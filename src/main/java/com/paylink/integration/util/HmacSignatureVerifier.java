package com.paylink.integration.util;

import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

@Component
public class HmacSignatureVerifier {

    private static final String HMAC_SHA256 = "HmacSHA256";
    private static final String SHA_256 = "SHA-256";
    private static final HexFormat HEX_FORMAT = HexFormat.of();

    public String computeHmacSha256Hex(byte[] payload, String secret) {
        if (payload == null || secret == null || secret.isEmpty()) {
            throw new IllegalArgumentException("Payload and secret must not be null or empty");
        }
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256);
            SecretKeySpec keySpec = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_SHA256);
            mac.init(keySpec);
            return HEX_FORMAT.formatHex(mac.doFinal(payload));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Unable to compute HMAC-SHA256 signature", ex);
        }
    }

    public boolean verify(byte[] payload, String secret, String providedSignature) {
        if (payload == null || secret == null || secret.isEmpty()
                || providedSignature == null || providedSignature.isBlank()) {
            return false;
        }
        String normalized = providedSignature.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("sha256=")) {
            normalized = normalized.substring("sha256=".length());
        }
        String expected = computeHmacSha256Hex(payload, secret);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                normalized.getBytes(StandardCharsets.UTF_8)
        );
    }

    public String sha256Hex(byte[] payload) {
        byte[] safeBytes = (payload != null) ? payload : new byte[0];
        try {
            MessageDigest digest = MessageDigest.getInstance(SHA_256);
            return HEX_FORMAT.formatHex(digest.digest(safeBytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }
}
