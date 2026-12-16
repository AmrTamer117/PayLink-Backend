package com.paylink.integration.service;

import com.paylink.biller.repository.BillerRepository;
import com.paylink.common.event.DomainEventPublisher;
import com.paylink.integration.dto.BillerInquiryRequest;
import com.paylink.integration.dto.BillerInquiryResponse;
import com.paylink.integration.dto.BillerPaymentRequest;
import com.paylink.integration.dto.BillerPaymentResponse;
import com.paylink.integration.dto.CallbackAckResponse;
import com.paylink.integration.dto.SettlementRecord;
import com.paylink.integration.factory.BillerAdapterFactory;
import com.paylink.integration.repository.BillerCallbackRepository;
import com.paylink.integration.util.HmacSignatureVerifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

@Service
public class BillerGatewayService {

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
        throw new UnsupportedOperationException("Not implemented yet");
    }

    public BillerPaymentResponse pay(BillerPaymentRequest request) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    public BillerPaymentResponse queryStatus(String billerCode, String paymentReference) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    public List<SettlementRecord> parseSettlementFile(String billerCode, String rawContent) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    public CallbackAckResponse processTopUpNetCallback(byte[] rawBody, String signatureHeader) {
        throw new UnsupportedOperationException("Not implemented yet");
    }
}
