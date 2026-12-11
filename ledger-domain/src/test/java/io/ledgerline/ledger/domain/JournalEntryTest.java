package io.ledgerline.ledger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.Ids.EntryId;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JournalEntryTest {

    private static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");

    private static AccountId account() {
        return new AccountId(UUID.randomUUID());
    }

    private static EntryId entryId() {
        return new EntryId(UUID.randomUUID());
    }

    @Test
    void acceptsBalancedEntry() {
        Money ten = Money.of("10.00", Currency.USD);
        assertThatCode(() -> new JournalEntry(entryId(),
                List.of(Posting.debit(account(), ten), Posting.credit(account(), ten)), NOW, "ok"))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsUnbalancedEntry() {
        assertThatThrownBy(() -> new JournalEntry(entryId(), List.of(
                Posting.debit(account(), Money.of("10.00", Currency.USD)),
                Posting.credit(account(), Money.of("9.99", Currency.USD))), NOW, "bad"))
                .isInstanceOf(LedgerException.UnbalancedEntry.class)
                .hasMessageContaining("1 minor units of USD");
    }

    @Test
    void rejectsSingleLegEntry() {
        assertThatThrownBy(() -> new JournalEntry(entryId(),
                List.of(Posting.debit(account(), Money.of("1.00", Currency.USD))), NOW, "bad"))
                .isInstanceOf(LedgerException.UnbalancedEntry.class);
    }

    @Test
    void crossCurrencyEntryMustBalanceInEachCurrency() {
        AccountId payer = account();
        AccountId usdClearing = account();
        AccountId eurClearing = account();
        AccountId payee = account();
        Money usd = Money.of("100.00", Currency.USD);
        Money eur = Money.of("92.00", Currency.EUR);

        assertThatCode(() -> new JournalEntry(entryId(), List.of(
                Posting.debit(payer, usd), Posting.credit(usdClearing, usd),
                Posting.debit(eurClearing, eur), Posting.credit(payee, eur)), NOW, "fx"))
                .doesNotThrowAnyException();

        // Debiting dollars and crediting euros "balances" numerically only if you ignore currency.
        assertThatThrownBy(() -> new JournalEntry(entryId(), List.of(
                Posting.debit(payer, Money.of("92.00", Currency.USD)),
                Posting.credit(payee, Money.of("92.00", Currency.EUR))), NOW, "bad fx"))
                .isInstanceOf(LedgerException.UnbalancedEntry.class);
    }

    @Test
    void postingsMustBePositive() {
        assertThatThrownBy(() -> Posting.debit(account(), Money.zero(Currency.USD)))
                .isInstanceOf(LedgerException.InvalidAmount.class);
        assertThatThrownBy(() -> Posting.credit(account(), Money.ofMinor(-5, Currency.USD)))
                .isInstanceOf(LedgerException.InvalidAmount.class);
    }

    @Test
    void overflowingTotalsAreRejectedInsteadOfWrappingToZero() {
        // Three debits whose sum is exactly 2^64 would wrap a plain long back to 0 and look
        // balanced with no credit at all. addExact must fail the entry instead.
        assertThatThrownBy(() -> new JournalEntry(entryId(), List.of(
                Posting.debit(account(), Money.ofMinor(Long.MAX_VALUE, Currency.USD)),
                Posting.debit(account(), Money.ofMinor(Long.MAX_VALUE, Currency.USD)),
                Posting.debit(account(), Money.ofMinor(2, Currency.USD))), NOW, "wrap"))
                .isInstanceOf(ArithmeticException.class);
    }

    @Test
    void postingsAreDefensivelyCopied() {
        Money ten = Money.of("10.00", Currency.USD);
        List<Posting> legs = new ArrayList<>(List.of(Posting.debit(account(), ten), Posting.credit(account(), ten)));
        JournalEntry entry = new JournalEntry(entryId(), legs, NOW, "copy");

        legs.add(Posting.debit(account(), ten));

        assertThat(entry.postings()).hasSize(2);
        assertThatThrownBy(() -> entry.postings().clear()).isInstanceOf(UnsupportedOperationException.class);
    }
}
