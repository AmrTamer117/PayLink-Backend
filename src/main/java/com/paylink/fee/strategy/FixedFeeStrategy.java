package com.paylink.fee.strategy;

import com.paylink.fee.model.FeeRule;
import com.paylink.fee.model.FeeType;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

@Component
public class FixedFeeStrategy implements FeeStrategy {

    @Override
    public FeeType supportedType() {
        return FeeType.FIXED;
    }

    @Override
    public BigDecimal calculate(FeeRule rule, BigDecimal billAmount) {
        if (rule.getFixedAmount() == null) {
            throw new IllegalStateException("fixedAmount must not be null for FIXED fee rule");
        }
        return rule.getFixedAmount().setScale(2, RoundingMode.HALF_UP);
    }
}
