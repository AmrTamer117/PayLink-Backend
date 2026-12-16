package com.paylink.integration.adapter;

import com.paylink.integration.config.BillerIntegrationSettings;
import com.paylink.integration.dto.BillerResponse;
import com.paylink.integration.dto.BillerSubmission;
import com.paylink.biller.model.ProcessingMode;
import org.springframework.stereotype.Component;

@Component
public class ElectroCoAdapter extends JsonBillerAdapterSupport {

    public ElectroCoAdapter(BillerHttpClient httpClient) {
        super(httpClient);
    }

    @Override
    public String billerCode() {
        return "ELECTROCO";
    }

    @Override
    public ProcessingMode processingMode() {
        return ProcessingMode.SYNC;
    }

    @Override
    public BillerResponse submit(
            BillerSubmission submission,
            BillerIntegrationSettings.AdapterSettings settings) {
        return submitJson(submission, settings);
    }
}
