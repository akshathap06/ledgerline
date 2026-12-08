package io.ledgerline.ledger.application;

import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.Ids.EntryId;
import io.ledgerline.ledger.domain.Ids.HoldId;
import io.ledgerline.ledger.domain.Money;

/** Results returned by {@link LedgerService}. */
public final class Results {

    private Results() {}

    /**
     * A posted entry. {@code replayed} is true when the request was a retry of an earlier request
     * with the same idempotency key, in which case nothing new was written.
     */
    public record Posted(EntryId entryId, boolean replayed) {
        static Posted replayedFrom(String entryId) {
            return new Posted(new EntryId(java.util.UUID.fromString(entryId)), true);
        }
    }

    public record HoldPlaced(HoldId holdId, boolean replayed) {}

    /** Balances on the account's normal side. {@code available = posted - held}. */
    public record Balance(AccountId account, Money posted, Money held, Money available) {}
}
