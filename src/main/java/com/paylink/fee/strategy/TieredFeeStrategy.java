package com.paylink.fee.strategy;

import com.paylink.fee.model.FeeRule;
import com.paylink.fee.model.FeeType;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

@Component
public class TieredFeeStrategy implements FeeStrategy {

    @Override
    public FeeType supportedType() {
        return FeeType.TIERED;
    }

    @Override
    public BigDecimal calculate(FeeRule rule, BigDecimal billAmount) {
        if (rule.getTierThreshold() == null || rule.getFixedAmount() == null || rule.getFeeAboveThreshold() == null) {
            throw new IllegalStateException("tierThreshold, fixedAmount, and feeAboveThreshold are required for TIERED fee rule");
        }
        BigDecimal fee = billAmount.compareTo(rule.getTierThreshold()) <= 0
                ? rule.getFixedAmount()
                : rule.getFeeAboveThreshold();

        return fee.setScale(2, RoundingMode.HALF_UP);
    }
}
