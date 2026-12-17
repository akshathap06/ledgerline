package io.ledgerline.ledger.service.postgres;

import static org.assertj.core.api.Assertions.assertThat;

import io.ledgerline.ledger.domain.Currency;
import io.ledgerline.ledger.domain.Hold;
import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.Ids.EntryId;
import io.ledgerline.ledger.domain.Ids.HoldId;
import io.ledgerline.ledger.domain.LedgerEvent;
import io.ledgerline.ledger.domain.Money;
import io.ledgerline.ledger.domain.Posting;
import io.ledgerline.ledger.service.postgres.OutboxSerializer.EntryPostedPayload;
import io.ledgerline.ledger.service.postgres.OutboxSerializer.HoldPlacedPayload;
import io.ledgerline.ledger.service.postgres.OutboxSerializer.HoldReleasedPayload;
import io.ledgerline.ledger.service.postgres.OutboxSerializer.PostingPayload;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Pins the outbox wire format that Kafka consumers depend on. */
class OutboxSerializerTest {

    private static final Instant AT = Instant.parse("2026-01-02T03:04:05Z");
    private static final AccountId CASH = new AccountId(UUID.randomUUID());
    private static final AccountId REVENUE = new AccountId(UUID.randomUUID());

    private final OutboxSerializer serializer = new OutboxSerializer();
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void entryPostedKeepsPostingOrderAndUsesMinorUnits() {
        EntryId entry = new EntryId(UUID.randomUUID());
        Money amount = Money.of("12.34", Currency.USD);
        LedgerEvent event = new LedgerEvent.EntryPosted(
                entry, List.of(Posting.debit(CASH, amount), Posting.credit(REVENUE, amount)), "sale", AT);

        OutboxSerializer.Row row = serializer.serialize(event);

        assertThat(row.aggregateType()).isEqualTo("journal_entry");
        assertThat(row.type()).isEqualTo("EntryPosted");
        assertThat(row.json()).contains("\"amountMinor\":1234").doesNotContain("12.34");
        assertThat(json.readValue(row.json(), EntryPostedPayload.class)).isEqualTo(new EntryPostedPayload(
                entry.toString(), "sale", "2026-01-02T03:04:05Z", List.of(
                        new PostingPayload(CASH.toString(), "DEBIT", 1234, "USD"),
                        new PostingPayload(REVENUE.toString(), "CREDIT", 1234, "USD"))));
    }

    @Test
    void holdPlacedCarriesZeroDecimalCurrencyAmountsUnscaled() {
        HoldId hold = new HoldId(UUID.randomUUID());
        Instant expires = AT.plusSeconds(900);
        LedgerEvent event = new LedgerEvent.HoldPlaced(hold, CASH, Money.of("500", Currency.JPY), expires, AT);

        OutboxSerializer.Row row = serializer.serialize(event);

        assertThat(row.aggregateType()).isEqualTo("hold");
        assertThat(row.type()).isEqualTo("HoldPlaced");
        assertThat(json.readValue(row.json(), HoldPlacedPayload.class)).isEqualTo(new HoldPlacedPayload(
                hold.toString(), CASH.toString(), 500, "JPY", "2026-01-02T03:19:05Z", "2026-01-02T03:04:05Z"));
    }

    @Test
    void holdReleasedAsVoidReportsZeroCaptured() {
        HoldId hold = new HoldId(UUID.randomUUID());
        LedgerEvent event = new LedgerEvent.HoldReleased(hold, Hold.Status.VOIDED, Money.zero(Currency.EUR), AT);

        OutboxSerializer.Row row = serializer.serialize(event);

        assertThat(row.aggregateType()).isEqualTo("hold");
        assertThat(row.type()).isEqualTo("HoldReleased");
        assertThat(json.readValue(row.json(), HoldReleasedPayload.class)).isEqualTo(new HoldReleasedPayload(
                hold.toString(), "VOIDED", 0, "EUR", "2026-01-02T03:04:05Z"));
    }
}
