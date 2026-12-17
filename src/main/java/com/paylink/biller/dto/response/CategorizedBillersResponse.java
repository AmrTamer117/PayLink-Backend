package com.paylink.biller.dto.response;

import java.util.List;
import java.util.Map;

public record CategorizedBillersResponse(
        int totalCount,
        Map<String, List<BillerSummaryResponse>> billersByCategory,
        List<BillerSummaryResponse> billers
) {}