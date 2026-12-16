package com.paylink.integration.service;

import com.paylink.integration.adapter.BillerAdapter;
import com.paylink.integration.adapter.BillerAdapterFactory;
import com.paylink.integration.config.BillerIntegrationSettings;
import com.paylink.integration.dto.BillerGatewayResult;
import com.paylink.integration.dto.BillerResponse;
import com.paylink.integration.dto.BillerSubmission;
import com.paylink.integration.dto.SubmissionContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class BillerGatewayService {

    private final BillerPaymentStateService paymentStateService;
    private final BillerAdapterFactory adapterFactory;
    private final BillerIntegrationSettings integrationSettings;

    public BillerGatewayResult submitPayment(Long paymentId) {
        SubmissionContext initialContext = paymentStateService.getSubmissionContext(paymentId);
        BillerAdapter adapter = adapterFactory.forBiller(
                initialContext.billerCode(), initialContext.processingMode());
        BillerIntegrationSettings.AdapterSettings settings = integrationSettings.forBiller(
                initialContext.billerCode(), initialContext.timeoutSeconds());

        SubmissionContext submissionContext = paymentStateService.markSentToBiller(paymentId);
        BillerResponse response = adapter.submit(new BillerSubmission(
                submissionContext.paymentId(),
                submissionContext.paymentReference(),
                submissionContext.amount(),
                submissionContext.customerInputs()), settings);
        var newStatus = paymentStateService.applyGatewayResponse(paymentId, response);
        return new BillerGatewayResult(paymentId, response.result(), newStatus,
                response.billerReference(), response.errorCode(), response.message());
    }
}
