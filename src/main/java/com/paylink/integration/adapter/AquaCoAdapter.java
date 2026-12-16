package com.paylink.integration.adapter;

import com.paylink.common.service.ConfigurationService;
import com.paylink.integration.dto.BillerInquiryRequest;
import com.paylink.integration.dto.BillerInquiryResponse;
import com.paylink.integration.dto.BillerPaymentRequest;
import com.paylink.integration.dto.BillerPaymentResponse;
import com.paylink.integration.dto.SettlementRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class AquaCoAdapter implements BillerAdapter {

    public static final String BILLER_CODE = "AQUACO";

    private final ConfigurationService configurationService;
    private final String baseUrl;

    public AquaCoAdapter(
            ConfigurationService configurationService,
            @Value("${paylink.billers.aquaco.base-url:http://localhost:8082}") String baseUrl
    ) {
        this.configurationService = configurationService;
        this.baseUrl = baseUrl;
    }

    @Override
    public String billerCode() {
        return BILLER_CODE;
    }

    @Override
    public BillerInquiryResponse inquire(BillerInquiryRequest request) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    @Override
    public BillerPaymentResponse pay(BillerPaymentRequest request) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    @Override
    public BillerPaymentResponse queryStatus(String paymentReference) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    @Override
    public List<SettlementRecord> parseSettlementFile(String rawContent) {
        throw new UnsupportedOperationException("Not implemented yet");
    }
}
