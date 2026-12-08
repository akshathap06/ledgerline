package io.ledgerline.ledger.application.port;

import io.ledgerline.ledger.domain.Account;
import io.ledgerline.ledger.domain.Hold;
import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.Ids.HoldId;
import io.ledgerline.ledger.domain.JournalEntry;
import io.ledgerline.ledger.domain.LedgerEvent;
import java.time.Instant;
import java.util.Optional;

/** Operations available inside one ledger transaction. */
public interface LedgerTx {

    Optional<Account> account(AccountId id);

    void createAccount(Account account);

    /** Sum of the account's postings, measured on its normal side, in minor units. */
    long postedBalance(AccountId id);

    /** Sum of the account's holds that are pending and unexpired at {@code now}. */
    long activeHoldTotal(AccountId id, Instant now);

    Optional<Hold> hold(HoldId id);

    void saveHold(Hold hold);

    void append(JournalEntry entry);

    /** Writes the event to the transactional outbox. */
    void emit(LedgerEvent event);

    Optional<IdempotencyRecord> idempotency(IdempotencyKey key);

    void saveIdempotency(IdempotencyRecord record);
}
