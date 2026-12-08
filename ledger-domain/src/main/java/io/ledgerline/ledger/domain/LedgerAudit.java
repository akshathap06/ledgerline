package io.ledgerline.ledger.domain;

import io.ledgerline.ledger.domain.Ids.AccountId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToLongFunction;

/**
 * Recomputes the ledger from its journal and checks the invariants that must always hold:
 *
 * <ol>
 *   <li><b>Trial balance:</b> for every currency, total debits equal total credits across the
 *       whole journal. Money is never created or destroyed.
 *   <li><b>Projection integrity:</b> every account's cached balance equals the sum of its postings.
 *   <li><b>Policy:</b> no account's posted balance is below what its balance policy allows.
 * </ol>
 *
 * <p>The same audit runs in the property tests, at the end of every chaos run, and inside the
 * reconciler against the event stream.
 */
public final class LedgerAudit {

    private LedgerAudit() {}

    public record Report(Map<Currency, Long> trialBalance, Map<AccountId, Long> recomputed, List<String> violations) {
        public boolean clean() {
            return violations.isEmpty();
        }
    }

    public static Report run(Iterable<JournalEntry> journal, Iterable<Account> accounts, ToLongFunction<AccountId> cachedBalance) {
        Map<AccountId, Account> byId = new HashMap<>();
        accounts.forEach(a -> byId.put(a.id(), a));

        Map<Currency, Long> trial = new EnumMap<>(Currency.class);
        Map<AccountId, Long> recomputed = new HashMap<>();
        List<String> violations = new ArrayList<>();

        for (JournalEntry entry : journal) {
            JournalEntry.netByCurrency(entry.postings()).forEach((c, v) -> trial.merge(c, v, Math::addExact));
            for (Posting p : entry.postings()) {
                Account account = byId.get(p.account());
                if (account == null) {
                    violations.add("entry %s posts to unknown account %s".formatted(entry.id(), p.account()));
                    continue;
                }
                recomputed.merge(p.account(), account.kind().signedDelta(p.side(), p.amount().minor()), Math::addExact);
            }
        }

        trial.forEach((currency, net) -> {
            if (net != 0) {
                violations.add("trial balance for %s is off by %d minor units".formatted(currency, net));
            }
        });

        for (Account account : byId.values()) {
            long fromJournal = recomputed.getOrDefault(account.id(), 0L);
            long cached = cachedBalance.applyAsLong(account.id());
            if (fromJournal != cached) {
                violations.add("account %s cached balance %d != journal balance %d".formatted(account.id(), cached, fromJournal));
            }
            if (fromJournal < account.policy().floorMinor()) {
                violations.add("account %s balance %d is below its floor %d".formatted(account.id(), fromJournal, account.policy().floorMinor()));
            }
        }
        return new Report(trial, recomputed, List.copyOf(violations));
    }
}
