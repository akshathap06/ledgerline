package io.ledgerline.ledger.service.postgres;

import io.ledgerline.ledger.domain.LedgerEvent;
import io.ledgerline.ledger.domain.Posting;
import java.util.List;
import tools.jackson.databind.json.JsonMapper;

/**
 * Turns domain events into outbox rows. The JSON shape is a public contract (consumers of the
 * Kafka topics depend on it), so it is defined here with explicit payload records rather than
 * by serializing domain classes directly, where a refactor could silently change the wire format.
 */
public final class OutboxSerializer {

    public record Row(String aggregateType, String type, String json) {}

    public record PostingPayload(String account, String side, long amountMinor, String currency) {}

    public record EntryPostedPayload(String entryId, String description, String occurredAt, List<PostingPayload> postings) {}

    public record HoldPlacedPayload(String holdId, String account, long amountMinor, String currency, String expiresAt, String occurredAt) {}

    public record HoldReleasedPayload(String holdId, String outcome, long capturedMinor, String currency, String occurredAt) {}

    private final JsonMapper json = JsonMapper.builder().build();

    public Row serialize(LedgerEvent event) {
        return switch (event) {
            case LedgerEvent.EntryPosted e -> new Row("journal_entry", "EntryPosted", json.writeValueAsString(new EntryPostedPayload(
                    e.entryId().toString(), e.description(), e.occurredAt().toString(),
                    e.postings().stream().map(OutboxSerializer::posting).toList())));
            case LedgerEvent.HoldPlaced h -> new Row("hold", "HoldPlaced", json.writeValueAsString(new HoldPlacedPayload(
                    h.holdId().toString(), h.account().toString(), h.amount().minor(), h.amount().currency().name(),
                    h.expiresAt().toString(), h.occurredAt().toString())));
            case LedgerEvent.HoldReleased r -> new Row("hold", "HoldReleased", json.writeValueAsString(new HoldReleasedPayload(
                    r.holdId().toString(), r.outcome().name(), r.captured().minor(), r.captured().currency().name(),
                    r.occurredAt().toString())));
        };
    }

    private static PostingPayload posting(Posting p) {
        return new PostingPayload(p.account().toString(), p.side().name(), p.amount().minor(), p.amount().currency().name());
    }
}
