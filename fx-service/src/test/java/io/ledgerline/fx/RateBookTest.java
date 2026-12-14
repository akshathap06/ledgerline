package io.ledgerline.fx;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.ledgerline.ledger.domain.Currency;
import java.math.BigDecimal;
import java.math.MathContext;
import org.junit.jupiter.api.Test;

class RateBookTest {

    @Test
    void sameCurrencyMidIsExactlyOne() {
        RateBook book = new RateBook(0);
        for (Currency currency : Currency.values()) {
            assertThat(book.mid(currency, currency)).isEqualByComparingTo(BigDecimal.ONE);
        }
    }

    @Test
    void usdLegsReturnTheSeedRates() {
        RateBook book = new RateBook(0);
        assertThat(book.mid(Currency.USD, Currency.JPY)).isEqualByComparingTo("151.20");
        assertThat(book.mid(Currency.USD, Currency.EUR)).isEqualByComparingTo("0.9210");
    }

    @Test
    void crossRateIsDerivedThroughUsd() {
        RateBook book = new RateBook(0);
        BigDecimal expected = new BigDecimal("0.7840").divide(new BigDecimal("0.9210"), MathContext.DECIMAL64);
        assertThat(book.mid(Currency.EUR, Currency.GBP)).isEqualByComparingTo(expected);
    }

    @Test
    void zeroVolatilityFreezesRatesAcrossTicks() {
        RateBook book = new RateBook(0);
        BigDecimal before = book.mid(Currency.GBP, Currency.INR);
        for (int i = 0; i < 100; i++) {
            book.tick();
        }
        assertThat(book.mid(Currency.GBP, Currency.INR)).isEqualByComparingTo(before);
    }

    @Test
    void driftingRatesStayPositiveAndRoundTripToOne() {
        RateBook book = new RateBook(0.05);
        for (int i = 0; i < 1_000; i++) {
            book.tick();
        }
        for (Currency currency : Currency.values()) {
            BigDecimal there = book.mid(Currency.USD, currency);
            BigDecimal back = book.mid(currency, Currency.USD);
            assertThat(there).isPositive();
            // DECIMAL64 keeps 16 significant digits, so the round trip is one within rounding noise.
            assertThat(there.multiply(back, MathContext.DECIMAL64))
                    .isCloseTo(BigDecimal.ONE, within(new BigDecimal("1e-14")));
        }
    }
}
