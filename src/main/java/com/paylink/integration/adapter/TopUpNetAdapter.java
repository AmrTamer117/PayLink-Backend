package com.paylink.integration.adapter;

import com.paylink.integration.config.BillerIntegrationSettings;
import com.paylink.integration.dto.BillerResponse;
import com.paylink.integration.dto.BillerSubmission;
import com.paylink.biller.model.ProcessingMode;
import org.springframework.stereotype.Component;

@Component
public class TopUpNetAdapter extends JsonBillerAdapterSupport {

    public TopUpNetAdapter(BillerHttpClient httpClient) {
        super(httpClient);
    }

    @Override
    public String billerCode() {
        return "TOPUPNET";
    }

    @Override
    public ProcessingMode processingMode() {
        return ProcessingMode.ASYNC_CALLBACK;
    }

    @Override
    public BillerResponse submit(
            BillerSubmission submission,
            BillerIntegrationSettings.AdapterSettings settings) {
        return submitJson(submission, settings);
    }
}
