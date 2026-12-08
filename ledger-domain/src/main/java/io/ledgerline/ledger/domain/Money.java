package io.ledgerline.ledger.domain;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * An exact amount of one currency, held as a count of minor units.
 *
 * <p>All arithmetic is overflow-checked ({@link Math#addExact}) and refuses to mix currencies.
 * A ledger that silently wraps around {@code Long.MAX_VALUE}, or adds dollars to euros, is
 * worse than one that throws.
 */
public record Money(long minor, Currency currency) implements Comparable<Money> {

    public Money {
        Objects.requireNonNull(currency, "currency");
    }

    public static Money zero(Currency currency) {
        return new Money(0, currency);
    }

    public static Money ofMinor(long minor, Currency currency) {
        return new Money(minor, currency);
    }

    /**
     * Parses a decimal amount such as {@code "12.34"}. Rejects amounts with more decimal places
     * than the currency allows rather than rounding them, because silent rounding of an
     * incoming payment amount is a correctness bug.
     */
    public static Money of(String decimal, Currency currency) {
        BigDecimal value = new BigDecimal(decimal);
        try {
            long minor = value.movePointRight(currency.scale()).longValueExact();
            return new Money(minor, currency);
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException(
                    "%s has more precision than %s allows (%d decimals)"
                            .formatted(decimal, currency, currency.scale()), e);
        }
    }

    public Money plus(Money other) {
        requireSameCurrency(other);
        return new Money(Math.addExact(minor, other.minor), currency);
    }

    public Money minus(Money other) {
        requireSameCurrency(other);
        return new Money(Math.subtractExact(minor, other.minor), currency);
    }

    public Money negate() {
        return new Money(Math.negateExact(minor), currency);
    }

    public boolean isPositive() {
        return minor > 0;
    }

    public boolean isNegative() {
        return minor < 0;
    }

    public boolean isZero() {
        return minor == 0;
    }

    public BigDecimal toDecimal() {
        return BigDecimal.valueOf(minor, currency.scale());
    }

    @Override
    public int compareTo(Money other) {
        requireSameCurrency(other);
        return Long.compare(minor, other.minor);
    }

    private void requireSameCurrency(Money other) {
        if (other.currency != currency) {
            throw new LedgerException.CurrencyMismatch(currency, other.currency);
        }
    }

    @Override
    public String toString() {
        return toDecimal().toPlainString() + " " + currency;
    }
}
