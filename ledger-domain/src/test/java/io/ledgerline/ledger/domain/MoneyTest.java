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
    void rejectsTextThatIsNotADecimalNumber() {
        // BigDecimal's NumberFormatException is an IllegalArgumentException, so callers that map
        // IllegalArgumentException to invalid_request cover garbage input as well as extra precision.
        for (String bad : new String[] {"", " ", "abc", "1,000.00", "12.34 USD", "$5", "0x10"}) {
            assertThatThrownBy(() -> Money.of(bad, Currency.USD))
                    .as("Money.of(\"%s\")", bad)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void parsesExponentNotationExactlyAndStillRefusesHiddenPrecision() {
        assertThat(Money.of("1E+2", Currency.USD).minor()).isEqualTo(10_000);
        assertThat(Money.of("1.5E+1", Currency.JPY).minor()).isEqualTo(15);
        assertThat(Money.of("125E-2", Currency.EUR).minor()).isEqualTo(125);
        assertThatThrownBy(() -> Money.of("1E-3", Currency.USD)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Money.of("5E-1", Currency.JPY)).isInstanceOf(IllegalArgumentException.class);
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
    void rejectsAmountsThatDoNotFitInALongOfMinorUnits() {
        // 92233720368547758.08 USD is Long.MAX_VALUE + 1 cents; parsing must fail, not wrap.
        assertThatThrownBy(() -> Money.of("92233720368547758.08", Currency.USD))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(Money.of("92233720368547758.07", Currency.USD).minor()).isEqualTo(Long.MAX_VALUE);
    }

    @Test
    void subtractionUnderflowThrowsAndMinusAlsoRefusesMixedCurrencies() {
        Money min = Money.ofMinor(Long.MIN_VALUE, Currency.USD);
        assertThatThrownBy(() -> min.minus(Money.ofMinor(1, Currency.USD))).isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> Money.of("1.00", Currency.USD).minus(Money.of("1.00", Currency.EUR)))
                .isInstanceOf(LedgerException.CurrencyMismatch.class);
    }

    @Test
    void zeroIsNeitherPositiveNorNegativeWhateverItsTextForm() {
        // "-0" and "0E+3" parse to the same zero as "0", so a negative-zero request cannot slip
        // past an isPositive() guard or compare unequal to Money.zero.
        for (String text : new String[] {"0", "0.00", "-0", "-0.00", "0E+3"}) {
            Money zero = Money.of(text, Currency.USD);
            assertThat(zero.isZero()).as(text).isTrue();
            assertThat(zero.isPositive()).as(text).isFalse();
            assertThat(zero.isNegative()).as(text).isFalse();
            assertThat(zero).as(text).isEqualTo(Money.zero(Currency.USD));
        }
    }

    @Test
    void sameMinorUnitsInDifferentCurrenciesAreNotEqual() {
        assertThat(Money.ofMinor(100, Currency.USD)).isNotEqualTo(Money.ofMinor(100, Currency.CAD));
    }

    @Test
    void negatingTheMostNegativeAmountThrowsInsteadOfWrapping() {
        Money min = Money.ofMinor(Long.MIN_VALUE, Currency.JPY);
        assertThatThrownBy(min::negate).isInstanceOf(ArithmeticException.class);
    }

    @Test
    void comparingDifferentCurrenciesIsRefused() {
        Money usd = Money.ofMinor(100, Currency.USD);
        Money cad = Money.ofMinor(100, Currency.CAD);
        assertThatThrownBy(() -> usd.compareTo(cad)).isInstanceOf(LedgerException.CurrencyMismatch.class);
    }

    @Test
    void rendersWithCurrencyScale() {
        assertThat(Money.ofMinor(1234, Currency.USD)).hasToString("12.34 USD");
        assertThat(Money.ofMinor(500, Currency.JPY)).hasToString("500 JPY");
    }
}
