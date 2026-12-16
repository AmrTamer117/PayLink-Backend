package com.paylink.integration.util;

import org.springframework.stereotype.Component;

@Component
public class HmacSignatureVerifier {

    public String computeHmacSha256Hex(byte[] payload, String secret) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    public boolean verify(byte[] payload, String secret, String providedSignature) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    public String sha256Hex(byte[] payload) {
        throw new UnsupportedOperationException("Not implemented yet");
    }
}
