package com.paylink.integration.adapter;

import com.paylink.biller.model.ProcessingMode;
import com.paylink.integration.config.BillerIntegrationSettings;
import com.paylink.integration.dto.BillerResponse;
import com.paylink.integration.dto.BillerSubmission;

public interface BillerAdapter {

    String billerCode();

    ProcessingMode processingMode();

    BillerResponse submit(
            BillerSubmission submission,
            BillerIntegrationSettings.AdapterSettings settings);
}
