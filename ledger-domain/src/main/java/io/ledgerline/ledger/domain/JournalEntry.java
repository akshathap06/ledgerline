package io.ledgerline.ledger.domain;

import io.ledgerline.ledger.domain.Ids.EntryId;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * An immutable, balanced set of postings recorded at one instant.
 *
 * <p>The constructor enforces the double-entry rule: for every currency in the entry, total
 * debits equal total credits. An unbalanced entry cannot be constructed, so it cannot be
 * stored. The Postgres schema enforces the same rule again with a deferred constraint trigger,
 * so a bug in this class could not slip an unbalanced entry past the database either.
 *
 * <p>A cross-currency entry (an FX conversion) balances per currency through FX clearing
 * accounts: debit the payer 100 USD, credit USD clearing 100 USD, debit EUR clearing 92 EUR,
 * credit the payee 92 EUR.
 */
public record JournalEntry(EntryId id, List<Posting> postings, Instant postedAt, String description) {

    public JournalEntry {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(postedAt, "postedAt");
        Objects.requireNonNull(description, "description");
        postings = List.copyOf(Objects.requireNonNull(postings, "postings"));
        if (postings.size() < 2) {
            throw new LedgerException.UnbalancedEntry("an entry needs at least two postings");
        }
        Map<Currency, Long> net = netByCurrency(postings);
        net.forEach((currency, sum) -> {
            if (sum != 0) {
                throw new LedgerException.UnbalancedEntry(
                        "debits and credits differ by %d minor units of %s".formatted(sum, currency));
            }
        });
    }

    /** Debits minus credits per currency. A valid entry is zero for every currency. */
    public static Map<Currency, Long> netByCurrency(List<Posting> postings) {
        Map<Currency, Long> net = new EnumMap<>(Currency.class);
        for (Posting p : postings) {
            long signed = p.side() == Side.DEBIT ? p.amount().minor() : Math.negateExact(p.amount().minor());
            net.merge(p.amount().currency(), signed, Math::addExact);
        }
        return net;
    }
}
