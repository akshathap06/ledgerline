package io.ledgerline.ledger.application.port;

import io.ledgerline.ledger.domain.Hold;
import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.Ids.HoldId;
import java.util.Optional;
import java.util.SortedSet;
import java.util.function.Function;

/**
 * Persistence port for the ledger. The Postgres adapter and the in-memory reference adapter both
 * implement it, and the same contract test suite runs against both.
 *
 * <p>The contract for {@link #inTransaction}:
 *
 * <ul>
 *   <li>All writes made through the {@link LedgerTx} commit together or not at all.
 *   <li>The idempotency key (if any) is locked first, then the accounts in {@code lockOrder}
 *       ascending, and they stay locked until the transaction ends. The fixed order is what keeps
 *       concurrent transfers deadlock-free.
 * </ul>
 */
public interface LedgerStore {

    <T> T inTransaction(Optional<IdempotencyKey> idempotencyKey, SortedSet<AccountId> lockOrder, Function<LedgerTx, T> work);

    /**
     * Unlocked read of a hold, used only to learn which account to lock. The hold's account never
     * changes, so the value is safe to use for lock planning; its status is re-read under lock.
     */
    Optional<Hold> findHold(HoldId id);
}
