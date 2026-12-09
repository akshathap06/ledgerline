package io.ledgerline.ledger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class MoneyTest {

    @Test
    void parsesDecimalIntoMinorUnits() {
        assertThat(Money.of("12.34", Currency.USD).minor()).isEqualTo(1234);
        assertThat(Money.of("500", Currency.JPY).minor()).isEqualTo(500);
        assertThat(Money.of("0.10", Currency.EUR).minor()).isEqualTo(10);
    }

    @Test
    void refusesToSilentlyRoundExtraPrecision() {
        assertThatThrownBy(() -> Money.of("1.005", Currency.USD)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Money.of("10.5", Currency.JPY)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void acceptsTrailingZerosBeyondScaleBecauseTheyLoseNoValue() {
        // Only non-zero digits past the currency's scale are rejected; "12.340" is still exactly 12.34.
        assertThat(Money.of("12.340", Currency.USD).minor()).isEqualTo(1234);
        assertThat(Money.of("500.00", Currency.JPY).minor()).isEqualTo(500);
    }

    @Test
    void parsesNegativeAmountsAndRoundTripsThroughDecimal() {
        Money refund = Money.of("-0.01", Currency.GBP);
        assertThat(refund.minor()).isEqualTo(-1);
        assertThat(refund.isNegative()).isTrue();
        assertThat(refund.toDecimal().toPlainString()).isEqualTo("-0.01");
    }

    @Test
    void refusesToMixCurrencies() {
        Money usd = Money.of("1.00", Currency.USD);
        Money eur = Money.of("1.00", Currency.EUR);
        assertThatThrownBy(() -> usd.plus(eur)).isInstanceOf(LedgerException.CurrencyMismatch.class);
    }

    @Test
    void overflowThrowsInsteadOfWrapping() {
        Money max = Money.ofMinor(Long.MAX_VALUE, Currency.USD);
        assertThatThrownBy(() -> max.plus(Money.ofMinor(1, Currency.USD))).isInstanceOf(ArithmeticException.class);
    }

    @Test
    void rendersWithCurrencyScale() {
        assertThat(Money.ofMinor(1234, Currency.USD)).hasToString("12.34 USD");
        assertThat(Money.ofMinor(500, Currency.JPY)).hasToString("500 JPY");
    }
}
