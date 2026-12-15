package io.ledgerline.ledger.domain;

import static org.assertj.core.api.Assertions.assertThat;

import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.Ids.EntryId;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LedgerAuditTest {

    private static final Instant NOW = Instant.parse("2026-12-15T10:00:00Z");

    private final AccountId cashId = new AccountId(UUID.randomUUID());
    private final AccountId walletId = new AccountId(UUID.randomUUID());
    private final Account cash = Account.system(cashId, "cash", Currency.USD, AccountKind.ASSET);
    private final Account wallet = Account.customerWallet(walletId, "alice", Currency.USD);

    private static JournalEntry transfer(AccountId debit, AccountId credit, String amount) {
        Money money = Money.of(amount, Currency.USD);
        return new JournalEntry(new EntryId(UUID.randomUUID()),
                List.of(Posting.debit(debit, money), Posting.credit(credit, money)), NOW, "test");
    }

    @Test
    void cleanJournalRecomputesBalancesOnEachAccountsNormalSide() {
        List<JournalEntry> journal = List.of(transfer(cashId, walletId, "10.00"), transfer(walletId, cashId, "2.50"));
        Map<AccountId, Long> cached = Map.of(cashId, 750L, walletId, 750L);

        LedgerAudit.Report report = LedgerAudit.run(journal, List.of(cash, wallet), cached::get);

        assertThat(report.clean()).isTrue();
        assertThat(report.trialBalance()).containsExactly(Map.entry(Currency.USD, 0L));
        assertThat(report.recomputed()).containsOnly(Map.entry(cashId, 750L), Map.entry(walletId, 750L));
    }

    @Test
    void flagsCachedBalanceThatDriftedFromTheJournal() {
        Map<AccountId, Long> cached = Map.of(cashId, 1000L, walletId, 999L);

        LedgerAudit.Report report = LedgerAudit.run(List.of(transfer(cashId, walletId, "10.00")), List.of(cash, wallet), cached::get);

        assertThat(report.violations())
                .containsExactly("account %s cached balance 999 != journal balance 1000".formatted(walletId));
    }

    @Test
    void accountWithoutPostingsIsAuditedAgainstZero() {
        LedgerAudit.Report report = LedgerAudit.run(List.of(), List.of(wallet), id -> 1L);

        assertThat(report.recomputed()).isEmpty();
        assertThat(report.violations())
                .containsExactly("account %s cached balance 1 != journal balance 0".formatted(walletId));
    }

    @Test
    void flagsWalletDrivenBelowItsNonNegativeFloor() {
        List<JournalEntry> journal = List.of(transfer(cashId, walletId, "10.00"), transfer(walletId, cashId, "15.00"));
        Map<AccountId, Long> cached = Map.of(cashId, -500L, walletId, -500L);

        LedgerAudit.Report report = LedgerAudit.run(journal, List.of(cash, wallet), cached::get);

        assertThat(report.violations())
                .containsExactly("account %s balance -500 is below its floor 0".formatted(walletId));
    }

    @Test
    void flagsPostingToUnknownAccountAndKeepsAuditingTheRest() {
        AccountId ghost = new AccountId(UUID.randomUUID());
        JournalEntry entry = transfer(cashId, ghost, "1.00");

        LedgerAudit.Report report = LedgerAudit.run(List.of(entry), List.of(cash), id -> 100L);

        assertThat(report.violations())
                .containsExactly("entry %s posts to unknown account %s".formatted(entry.id(), ghost));
        assertThat(report.recomputed()).containsOnly(Map.entry(cashId, 100L));
        assertThat(report.trialBalance()).containsEntry(Currency.USD, 0L);
    }
}
