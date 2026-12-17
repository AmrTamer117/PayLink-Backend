package com.paylink.integration.factory;

import com.paylink.common.exception.BillerIntegrationException;
import com.paylink.common.service.ConfigurationService;
import com.paylink.integration.adapter.AquaCoAdapter;
import com.paylink.integration.adapter.BillerAdapter;
import com.paylink.integration.adapter.ElectroCoAdapter;
import com.paylink.integration.adapter.TopUpNetAdapter;
import com.paylink.integration.dto.BillerInquiryRequest;
import com.paylink.integration.dto.BillerInquiryResponse;
import com.paylink.integration.dto.BillerPaymentRequest;
import com.paylink.integration.dto.BillerPaymentResponse;
import com.paylink.integration.dto.SettlementRecord;
import com.paylink.integration.util.HmacSignatureVerifier;
import com.paylink.integration.util.SensitiveDataMasker;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BillerAdapterFactoryTest {

    @Test
    void factory_AutoRegistersAllThreeBillersByBillerCodeCaseInsensitively() {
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
        assertThat(factory.supports("  ")).isFalse();
        assertThat(factory.supports(null)).isFalse();
    }

    @Test
    void factory_SpringContextAutoRegistersDummyFourthAdapterBeanWithZeroFactoryChanges() {
        try (AnnotationConfigApplicationContext ctx =
                     new AnnotationConfigApplicationContext(SpringPlugAndPlayConfig.class)) {
            BillerAdapterFactory factory = ctx.getBean(BillerAdapterFactory.class);

            assertThat(factory.registeredBillerCodes())
                    .containsExactlyInAnyOrder("ELECTROCO", "AQUACO", "TOPUPNET", "GASCO");
            assertThat(factory.getAdapter("ELECTROCO")).isInstanceOf(ElectroCoAdapter.class);
            assertThat(factory.getAdapter("AQUACO")).isInstanceOf(AquaCoAdapter.class);
            assertThat(factory.getAdapter("TOPUPNET")).isInstanceOf(TopUpNetAdapter.class);
            assertThat(factory.getAdapter("GASCO").billerCode()).isEqualTo("GASCO");
        }
    }

    @Test
    void factory_UnknownOrBlankBillerCode_ThrowsCleanDomainException() {
        BillerAdapterFactory factory = new BillerAdapterFactory(List.of(stubAdapter("ELECTROCO")));

        assertThatThrownBy(() -> factory.getAdapter("UNKNOWN_BILLER"))
                .isInstanceOf(BillerIntegrationException.class)
                .hasMessageContaining("UNKNOWN_BILLER")
                .extracting(ex -> ((BillerIntegrationException) ex).getErrorCode())
                .isEqualTo("UNSUPPORTED_BILLER");

        assertThatThrownBy(() -> factory.getAdapter("   "))
                .isInstanceOf(BillerIntegrationException.class)
                .extracting(ex -> ((BillerIntegrationException) ex).getErrorCode())
                .isEqualTo("INVALID_BILLER_CODE");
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

        String withExplicit = "raw payload leaked my-top-secret-key here";
        assertThat(SensitiveDataMasker.mask(withExplicit, "my-top-secret-key"))
                .doesNotContain("my-top-secret-key")
                .contains("***MASKED***");

        String withQuerySecret = "GET https://biller.eg/api?api_key=live-key-99&token=tok-77";
        assertThat(SensitiveDataMasker.mask(withQuerySecret))
                .doesNotContain("live-key-99")
                .doesNotContain("tok-77")
                .contains("api_key=***MASKED***")
                .contains("token=***MASKED***");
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
        assertThat(verifier.verify(body, secret, "sha256=" + validSig)).isTrue();
        assertThat(verifier.verify(null, secret, validSig)).isFalse();
        assertThat(verifier.verify(body, "", validSig)).isFalse();
        assertThat(verifier.sha256Hex(body)).hasSize(64);
        assertThat(verifier.sha256Hex(null)).hasSize(64);

        assertThatThrownBy(() -> verifier.computeHmacSha256Hex(null, secret))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> verifier.computeHmacSha256Hex(body, ""))
                .isInstanceOf(IllegalArgumentException.class);

        // Blank billerCode on adapter fails fast on factory construction
        assertThatThrownBy(() -> new BillerAdapterFactory(List.of(stubAdapter("  "))))
                .isInstanceOf(IllegalStateException.class);
    }

    @Configuration
    static class SpringPlugAndPlayConfig {

        @Bean
        ConfigurationService configurationService() {
            return Mockito.mock(ConfigurationService.class);
        }

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        ElectroCoAdapter electroCoAdapter(ConfigurationService cfg, ObjectMapper mapper) {
            return new ElectroCoAdapter(cfg, mapper, "http://localhost:8081", "test-electroco-secret");
        }

        @Bean
        AquaCoAdapter aquaCoAdapter(ConfigurationService cfg) {
            return new AquaCoAdapter(cfg, "http://localhost:8082");
        }

        @Bean
        TopUpNetAdapter topUpNetAdapter(ConfigurationService cfg, ObjectMapper mapper) {
            return new TopUpNetAdapter(cfg, mapper, "http://localhost:8083");
        }

        @Bean
        BillerAdapter dummyFourthGasCoAdapter() {
            return stubAdapter("GASCO");
        }

        @Bean
        BillerAdapterFactory billerAdapterFactory(List<BillerAdapter> adapters) {
            return new BillerAdapterFactory(adapters);
        }
    }

    private static BillerAdapter stubAdapter(String code) {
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
