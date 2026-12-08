package io.ledgerline.ledger.domain;

import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.Ids.EntryId;
import io.ledgerline.ledger.domain.Ids.HoldId;
import java.time.Instant;
import java.util.List;

/**
 * Facts the ledger publishes. They are written to the transactional outbox in the same database
 * transaction as the change they describe, so an event exists if and only if its change
 * committed.
 */
public sealed interface LedgerEvent {

    Instant occurredAt();

    /** Key used to partition events in Kafka, so all events for one entry or hold stay ordered. */
    String aggregateId();

    record EntryPosted(EntryId entryId, List<Posting> postings, String description, Instant occurredAt)
            implements LedgerEvent {
        public EntryPosted {
            postings = List.copyOf(postings);
        }

        @Override
        public String aggregateId() {
            return entryId.toString();
        }
    }

    record HoldPlaced(HoldId holdId, AccountId account, Money amount, Instant expiresAt, Instant occurredAt)
            implements LedgerEvent {
        @Override
        public String aggregateId() {
            return holdId.toString();
        }
    }

    record HoldReleased(HoldId holdId, Hold.Status outcome, Money captured, Instant occurredAt)
            implements LedgerEvent {
        @Override
        public String aggregateId() {
            return holdId.toString();
        }
    }
}
