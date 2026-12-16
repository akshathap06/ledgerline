package io.ledgerline.ledger.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class CurrencyTest {

    @ParameterizedTest
    @EnumSource(Currency.class)
    void scaleMatchesTheIso4217MinorUnitsKnownToTheJdk(Currency currency) {
        java.util.Currency iso = java.util.Currency.getInstance(currency.name());
        assertThat(currency.scale()).isEqualTo(iso.getDefaultFractionDigits());
    }

    @Test
    void yenHasNoMinorUnitAndTheRestUseCents() {
        assertThat(Currency.JPY.scale()).isZero();
        assertThat(Currency.USD.scale()).isEqualTo(2);
        assertThat(Currency.INR.scale()).isEqualTo(2);
    }

    @ParameterizedTest
    @EnumSource(Currency.class)
    void oneMajorUnitIsTenToTheScaleMinorUnits(Currency currency) {
        long expected = (long) Math.pow(10, currency.scale());
        assertThat(Money.of("1", currency).minor()).isEqualTo(expected);
    }
}
