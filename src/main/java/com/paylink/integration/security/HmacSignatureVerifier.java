package com.paylink.integration.security;

import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;

@Component
public class HmacSignatureVerifier {

    public boolean isValid(byte[] payload, String secret, String providedSignature) {
        if (payload == null || secret == null || secret.isBlank()
                || providedSignature == null || providedSignature.isBlank()) {
            return false;
        }
        String signature = providedSignature.trim();
        if (signature.regionMatches(true, 0, "sha256=", 0, 7)) {
            signature = signature.substring(7);
        }
        byte[] providedBytes;
        try {
            providedBytes = HexFormat.of().parseHex(signature);
        } catch (IllegalArgumentException exception) {
            return false;
        }
        byte[] expectedBytes = HexFormat.of().parseHex(sign(payload, secret));
        return MessageDigest.isEqual(expectedBytes, providedBytes);
    }

    public String sign(byte[] payload, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(payload));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("HMAC-SHA256 is unavailable", exception);
        }
    }

}
