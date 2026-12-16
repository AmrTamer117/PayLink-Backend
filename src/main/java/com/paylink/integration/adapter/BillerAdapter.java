package com.paylink.integration.adapter;

import com.paylink.integration.dto.BillerInquiryRequest;
import com.paylink.integration.dto.BillerInquiryResponse;
import com.paylink.integration.dto.BillerPaymentRequest;
import com.paylink.integration.dto.BillerPaymentResponse;
import com.paylink.integration.dto.SettlementRecord;

import java.util.List;

public interface BillerAdapter {

    String billerCode();

    BillerInquiryResponse inquire(BillerInquiryRequest request);

    BillerPaymentResponse pay(BillerPaymentRequest request);

    BillerPaymentResponse queryStatus(String paymentReference);

    List<SettlementRecord> parseSettlementFile(String rawContent);
}
