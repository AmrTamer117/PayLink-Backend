package com.paylink.common;

import com.paylink.common.model.Money;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MoneyTest {

    @Test
    void constructor_NormalizesToScale2UsingHalfUpRounding() {
        Money roundedUp = new Money(new BigDecimal("10.125"), "EGP");
        Money roundedDown = new Money(new BigDecimal("10.124"), "EGP");
        Money wholeNumber = Money.ofEgp(new BigDecimal("50"));

        assertThat(roundedUp.getAmount()).isEqualTo(new BigDecimal("10.13"));
        assertThat(roundedUp.getAmount().scale()).isEqualTo(2);
        assertThat(roundedDown.getAmount()).isEqualTo(new BigDecimal("10.12"));
        assertThat(wholeNumber.getAmount()).isEqualTo(new BigDecimal("50.00"));
        assertThat(wholeNumber.getAmount().scale()).isEqualTo(2);
    }

    @Test
    void constructor_BlankOrNullCurrencyDefaultsToEgpAndNullAmountThrows() {
        assertThat(new Money(new BigDecimal("12.34"), null).getCurrency()).isEqualTo(Money.DEFAULT_CURRENCY);
        assertThat(new Money(new BigDecimal("12.34"), "   ").getCurrency()).isEqualTo(Money.DEFAULT_CURRENCY);
        assertThat(Money.zeroEgp()).isEqualTo(Money.ofEgp(BigDecimal.ZERO));

        assertThatThrownBy(() -> new Money(null, "EGP"))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void addAndSubtract_ExactDecimalArithmeticWithScale2() {
        Money bill = Money.ofEgp(new BigDecimal("350.00"));
        Money fee = Money.ofEgp(new BigDecimal("2.50"));

        Money total = bill.add(fee);
        Money remainder = total.subtract(Money.ofEgp(new BigDecimal("100.00")));

        assertThat(total.getAmount()).isEqualTo(new BigDecimal("352.50"));
        assertThat(total.getAmount().scale()).isEqualTo(2);
        assertThat(remainder.getAmount()).isEqualTo(new BigDecimal("252.50"));
        assertThat(total.isGreaterThan(bill)).isTrue();
        assertThat(bill.isGreaterThan(total)).isFalse();
    }

    @Test
    void negativeAmounts_DetectedCorrectlyByIsNegative() {
        Money balance = Money.ofEgp(new BigDecimal("100.00"));
        Money debit = Money.ofEgp(new BigDecimal("150.25"));

        Money overdrawn = balance.subtract(debit);

        assertThat(overdrawn.getAmount()).isEqualTo(new BigDecimal("-50.25"));
        assertThat(overdrawn.getAmount().scale()).isEqualTo(2);
        assertThat(overdrawn.isNegative()).isTrue();
        assertThat(Money.zeroEgp().isNegative()).isFalse();
        assertThat(balance.isNegative()).isFalse();
    }

    @Test
    void currencyMismatch_ThrowsIllegalArgumentExceptionOnArithmeticAndComparison() {
        Money egp = new Money(new BigDecimal("100.00"), "EGP");
        Money usd = new Money(new BigDecimal("10.00"), "USD");

        assertThatThrownBy(() -> egp.add(usd))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Currency mismatch");
        assertThatThrownBy(() -> egp.subtract(usd))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Currency mismatch");
        assertThatThrownBy(() -> egp.isGreaterThan(usd))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Currency mismatch");
    }
}
