package io.ledgerline.ledger.domain;

/**
 * How low an account's available balance may go.
 *
 * <p>Customer wallets are {@link NonNegative}. Internal system accounts, such as the inflow account
 * that represents money arriving from outside the ledger, are {@link Unbounded}: their balance is
 * the mirror image of everything customers hold, so it is expected to go negative.
 */
public sealed interface BalancePolicy {

    /**
     * Whether an account may end up with this available balance, in minor units.
     *
     * <p>The caller passes the available balance (posted balance minus holds that have not expired) as it would be
     * after the write, so a hold that would push it below the floor is refused just like a transfer.
     */
    boolean permits(long availableMinor);

    /**
     * The lowest balance this policy allows, in minor units; {@link #permits} is true at this value
     * and false one unit below it (except for {@link Unbounded}, whose floor is {@code Long.MIN_VALUE}).
     *
     * <p>{@link LedgerAudit} compares the posted balance recomputed from the journal against this
     * floor. Holds only ever lower the available balance, so a posted balance below the floor means
     * the write-time check was bypassed.
     */
    long floorMinor();

    /** Never below zero: the policy for customer wallets. */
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

    /**
     * May go down to {@code -limitMinor}. A limit of zero behaves like {@link NonNegative}; the
     * limit is at most {@code Long.MAX_VALUE}, so negating it never overflows.
     */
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

    /** No floor at all: the policy for internal system accounts. */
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
