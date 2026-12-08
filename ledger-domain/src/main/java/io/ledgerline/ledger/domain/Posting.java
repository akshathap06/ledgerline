package io.ledgerline.ledger.domain;

import io.ledgerline.ledger.domain.Ids.AccountId;
import java.util.Objects;

/** One leg of a journal entry: a strictly positive amount on one side of one account. */
public record Posting(AccountId account, Side side, Money amount) {

    public Posting {
        Objects.requireNonNull(account, "account");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(amount, "amount");
        if (!amount.isPositive()) {
            throw new LedgerException.InvalidAmount("posting amount must be positive, got " + amount);
        }
    }

    public static Posting debit(AccountId account, Money amount) {
        return new Posting(account, Side.DEBIT, amount);
    }

    public static Posting credit(AccountId account, Money amount) {
        return new Posting(account, Side.CREDIT, amount);
    }
}
