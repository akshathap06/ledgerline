package io.ledgerline.ledger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.Ids.EntryId;
import io.ledgerline.ledger.domain.Ids.HoldId;
import io.ledgerline.ledger.domain.LedgerEvent.EntryPosted;
import io.ledgerline.ledger.domain.LedgerEvent.HoldPlaced;
import io.ledgerline.ledger.domain.LedgerEvent.HoldReleased;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LedgerEventTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final AccountId FROM = new AccountId(UUID.randomUUID());
    private static final AccountId TO = new AccountId(UUID.randomUUID());
    private static final Money TEN = Money.of("10.00", Currency.USD);

    @Test
    void entryPostedIsPartitionedByItsEntryId() {
        EntryId entryId = new EntryId(UUID.randomUUID());
        EntryPosted event = new EntryPosted(
                entryId, List.of(Posting.debit(FROM, TEN), Posting.credit(TO, TEN)), "transfer", NOW);

        assertThat(event.aggregateId()).isEqualTo(entryId.value().toString());
        assertThat(event.occurredAt()).isEqualTo(NOW);
    }

    @Test
    void entryPostedCopiesPostingsSoLaterChangesToTheSourceListDoNotLeakIn() {
        List<Posting> source = new ArrayList<>(List.of(Posting.debit(FROM, TEN), Posting.credit(TO, TEN)));
        EntryPosted event = new EntryPosted(new EntryId(UUID.randomUUID()), source, "transfer", NOW);

        source.clear();

        assertThat(event.postings()).hasSize(2);
        assertThatThrownBy(() -> event.postings().add(Posting.debit(FROM, TEN)))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void entryPostedRejectsNullPostings() {
        assertThatThrownBy(() -> new EntryPosted(new EntryId(UUID.randomUUID()), null, "x", NOW))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void placeAndReleaseOfOneHoldShareAPartitionKeySoTheyStayOrdered() {
        HoldId holdId = new HoldId(UUID.randomUUID());
        HoldPlaced placed = new HoldPlaced(holdId, FROM, TEN, NOW.plusSeconds(600), NOW);
        HoldReleased released = new HoldReleased(holdId, Hold.Status.CAPTURED, TEN, NOW.plusSeconds(60));

        assertThat(placed.aggregateId())
                .isEqualTo(released.aggregateId())
                .isEqualTo(holdId.value().toString());
    }

    @Test
    void differentHoldsOnTheSameAccountGetDifferentPartitionKeys() {
        HoldPlaced first = new HoldPlaced(new HoldId(UUID.randomUUID()), FROM, TEN, NOW.plusSeconds(600), NOW);
        HoldPlaced second = new HoldPlaced(new HoldId(UUID.randomUUID()), FROM, TEN, NOW.plusSeconds(600), NOW);

        assertThat(first.aggregateId()).isNotEqualTo(second.aggregateId());
    }
}
