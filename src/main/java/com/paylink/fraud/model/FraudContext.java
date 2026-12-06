package com.paylink.fraud.model;

import com.paylink.common.model.Money;
import lombok.Builder;
import lombok.Value;

import java.math.BigDecimal;

@Value
@Builder
public class FraudContext {
    Long customerId;
    Money totalAmount;
    BigDecimal paidToday;
    BigDecimal dailyLimit;
    BigDecimal singlePaymentMin;
    BigDecimal singlePaymentMax;
    long recentPaymentCount;
    int maxVelocityAttempts;
    boolean accountBlocked;
}