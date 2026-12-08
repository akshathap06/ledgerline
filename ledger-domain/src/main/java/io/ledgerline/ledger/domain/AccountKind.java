package io.ledgerline.ledger.domain;

/**
 * Standard accounting classification. Each kind has a normal side: the side on which a posting
 * increases the account's balance.
 *
 * <p>Customer wallets are {@link #LIABILITY} accounts: money a customer holds with us is money we
 * owe them, so crediting a wallet increases it. The cash we hold at a partner bank is an
 * {@link #ASSET}, so funding a wallet debits cash and credits the wallet, and both go up.
 */
public enum AccountKind {
    ASSET(Side.DEBIT),
    EXPENSE(Side.DEBIT),
    LIABILITY(Side.CREDIT),
    EQUITY(Side.CREDIT),
    REVENUE(Side.CREDIT);

    private final Side normalSide;

    AccountKind(Side normalSide) {
        this.normalSide = normalSide;
    }

    public Side normalSide() {
        return normalSide;
    }

    /**
     * How a posting of {@code amount} on {@code side} changes this account's balance, measured
     * on the account's normal side. Positive means the balance goes up.
     */
    public long signedDelta(Side side, long amount) {
        return side == normalSide ? amount : Math.negateExact(amount);
    }
}
