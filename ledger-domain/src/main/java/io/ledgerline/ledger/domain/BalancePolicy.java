package io.ledgerline.ledger.domain;

/**
 * How low an account's available balance may go.
 *
 * <p>Customer wallets are {@link NonNegative}. Internal system accounts, such as the inflow account
 * that represents money arriving from outside the ledger, are {@link Unbounded}: their balance is
 * the mirror image of everything customers hold, so it is expected to go negative.
 */
public sealed interface BalancePolicy {

    /** Whether an account may end up with this available balance, in minor units. */
    boolean permits(long availableMinor);

    long floorMinor();

    record NonNegative() implements BalancePolicy {
        @Override
        public boolean permits(long availableMinor) {
            return availableMinor >= 0;
        }

        @Override
        public long floorMinor() {
            return 0;
        }
    }

    record Overdraft(long limitMinor) implements BalancePolicy {
        public Overdraft {
            if (limitMinor < 0) {
                throw new IllegalArgumentException("overdraft limit must be >= 0");
            }
        }

        @Override
        public boolean permits(long availableMinor) {
            return availableMinor >= -limitMinor;
        }

        @Override
        public long floorMinor() {
            return -limitMinor;
        }
    }

    record Unbounded() implements BalancePolicy {
        @Override
        public boolean permits(long availableMinor) {
            return true;
        }

        @Override
        public long floorMinor() {
            return Long.MIN_VALUE;
        }
    }

    static BalancePolicy nonNegative() {
        return new NonNegative();
    }

    static BalancePolicy unbounded() {
        return new Unbounded();
    }

    static BalancePolicy overdraft(long limitMinor) {
        return new Overdraft(limitMinor);
    }
}
