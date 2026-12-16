package com.paylink.fee.strategy;

import com.paylink.fee.model.FeeRule;
import com.paylink.fee.model.FeeType;

import java.math.BigDecimal;

public interface FeeStrategy {

    FeeType supportedType();

    BigDecimal calculate(FeeRule rule, BigDecimal billAmount);
}
