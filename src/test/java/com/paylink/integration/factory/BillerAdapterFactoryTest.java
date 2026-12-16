package com.paylink.integration.factory;

import com.paylink.common.exception.BillerIntegrationException;
import com.paylink.integration.adapter.BillerAdapter;
import com.paylink.integration.dto.BillerInquiryRequest;
import com.paylink.integration.dto.BillerInquiryResponse;
import com.paylink.integration.dto.BillerPaymentRequest;
import com.paylink.integration.dto.BillerPaymentResponse;
import com.paylink.integration.dto.SettlementRecord;
import com.paylink.integration.util.HmacSignatureVerifier;
import com.paylink.integration.util.SensitiveDataMasker;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BillerAdapterFactoryTest {

    @Test
    void factory_AutoRegistersAllAdaptersByBillerCodeCaseInsensitively() {
        BillerAdapter electroCo = stubAdapter("ELECTROCO");
        BillerAdapter aquaCo = stubAdapter("AQUACO");
        BillerAdapter topUpNet = stubAdapter("TOPUPNET");

        BillerAdapterFactory factory = new BillerAdapterFactory(List.of(electroCo, aquaCo, topUpNet));

        assertThat(factory.registeredBillerCodes()).containsExactlyInAnyOrder("ELECTROCO", "AQUACO", "TOPUPNET");
        assertThat(factory.getAdapter("electroco")).isSameAs(electroCo);
        assertThat(factory.getAdapter("AQUACO")).isSameAs(aquaCo);
        assertThat(factory.getAdapter("TopUpNet")).isSameAs(topUpNet);
        assertThat(factory.supports("TOPUPNET")).isTrue();
        assertThat(factory.supports("UNKNOWN")).isFalse();
    }

    @Test
    void factory_AddingNewBillerAdapterRequiresZeroFactoryChanges_HardCase8() {
        BillerAdapter gasCo = stubAdapter("GASCO");
        BillerAdapterFactory factory = new BillerAdapterFactory(List.of(
                stubAdapter("ELECTROCO"),
                stubAdapter("AQUACO"),
                stubAdapter("TOPUPNET"),
                gasCo
        ));

        assertThat(factory.getAdapter("GASCO")).isSameAs(gasCo);
        assertThat(factory.registeredBillerCodes()).hasSize(4);
    }

    @Test
    void factory_UnknownBillerCode_ThrowsUnsupportedBillerException() {
        BillerAdapterFactory factory = new BillerAdapterFactory(List.of(stubAdapter("ELECTROCO")));

        assertThatThrownBy(() -> factory.getAdapter("UNKNOWN_BILLER"))
                .isInstanceOf(BillerIntegrationException.class)
                .hasMessageContaining("UNKNOWN_BILLER");
    }

    @Test
    void factory_DuplicateBillerCode_FailsFastOnStartup() {
        assertThatThrownBy(() -> new BillerAdapterFactory(List.of(
                stubAdapter("ELECTROCO"),
                stubAdapter("electroco")
        ))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void sensitiveDataMasker_MasksJsonXmlBearerAndExplicitSecrets_Oq40() {
        String json = "{\"apiKey\":\"k-123\",\"token\":\"tok-456\",\"status\":\"FAILED\"}";
        String maskedJson = SensitiveDataMasker.mask(json);
        assertThat(maskedJson)
                .doesNotContain("k-123")
                .doesNotContain("tok-456")
                .contains("***MASKED***")
                .contains("\"status\":\"FAILED\"");

        String xml = "<aq:Fault><aq:Password>p@ss123</aq:Password><aq:ErrorCode>AQ_ERR</aq:ErrorCode></aq:Fault>";
        String maskedXml = SensitiveDataMasker.mask(xml);
        assertThat(maskedXml)
                .doesNotContain("p@ss123")
                .contains("<aq:Password>***MASKED***</aq:Password>")
                .contains("<aq:ErrorCode>AQ_ERR</aq:ErrorCode>");

        String headerText = "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.secret.sig";
        assertThat(SensitiveDataMasker.mask(headerText))
                .doesNotContain("eyJhbGciOiJIUzI1NiJ9")
                .contains("Bearer ***MASKED***");
    }

    @Test
    void hmacSignatureVerifier_VerifiesValidAndRejectsTamperedOrMissingSignature() {
        HmacSignatureVerifier verifier = new HmacSignatureVerifier();
        byte[] body = "{\"eventId\":\"TUN-EVT-1\",\"status\":\"success\"}".getBytes(StandardCharsets.UTF_8);
        String secret = "dev-only-topupnet-local-secret";

        String validSig = verifier.computeHmacSha256Hex(body, secret);

        assertThat(validSig).hasSize(64);
        assertThat(verifier.verify(body, secret, validSig)).isTrue();
        assertThat(verifier.verify(body, secret, validSig.toUpperCase())).isTrue();
        assertThat(verifier.verify(body, secret, "0".repeat(64))).isFalse();
        assertThat(verifier.verify(body, secret, null)).isFalse();
        assertThat(verifier.verify(body, secret, "")).isFalse();
        assertThat(verifier.sha256Hex(body)).hasSize(64);
    }

    private BillerAdapter stubAdapter(String code) {
        return new BillerAdapter() {
            @Override
            public String billerCode() {
                return code;
            }

            @Override
            public BillerInquiryResponse inquire(BillerInquiryRequest request) {
                return null;
            }

            @Override
            public BillerPaymentResponse pay(BillerPaymentRequest request) {
                return null;
            }

            @Override
            public BillerPaymentResponse queryStatus(String paymentReference) {
                return null;
            }

            @Override
            public List<SettlementRecord> parseSettlementFile(String rawContent) {
                return List.of();
            }
        };
    }
}
