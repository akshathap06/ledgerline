package io.ledgerline.ledger.domain;

/**
 * ISO 4217 currencies supported by the ledger, with their minor-unit scale.
 *
 * <p>Amounts are always stored as a {@code long} count of minor units (cents, pence, yen), so the
 * ledger never does floating-point arithmetic on money. The scale says how many decimal places
 * a human-readable amount may carry: {@code 12.34 USD} is 1234 minor units, while JPY has no
 * minor unit, so {@code 500 JPY} is 500.
 */
public enum Currency {
    USD(2),
    EUR(2),
    GBP(2),
    CAD(2),
    INR(2),
    JPY(0);

    private final int scale;

    Currency(int scale) {
        this.scale = scale;
    }

    /** Number of decimal places in the currency's minor unit. */
    public int scale() {
        return scale;
    }
}
