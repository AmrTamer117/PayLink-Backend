package com.paylink.fee.strategy;

import com.paylink.fee.model.FeeRule;
import com.paylink.fee.model.FeeType;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

@Component
public class PercentageFeeStrategy implements FeeStrategy {

    @Override
    public FeeType supportedType() {
        return FeeType.PERCENTAGE;
    }

    @Override
    public BigDecimal calculate(FeeRule rule, BigDecimal billAmount) {
        if (rule.getPercentageRate() == null) {
            throw new IllegalStateException("percentageRate must not be null for PERCENTAGE fee rule");
        }
        BigDecimal computed = billAmount.multiply(rule.getPercentageRate())
                .setScale(2, RoundingMode.HALF_UP);

        if (rule.getMinFee() != null) {
            return computed.max(rule.getMinFee()).setScale(2, RoundingMode.HALF_UP);
        }
        return computed;
    }
}
