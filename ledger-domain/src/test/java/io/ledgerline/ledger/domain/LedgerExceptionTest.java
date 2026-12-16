package io.ledgerline.ledger.domain;

import static org.assertj.core.api.Assertions.assertThat;

import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.Ids.HoldId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LedgerExceptionTest {

    private static final AccountId ACCOUNT = new AccountId(UUID.fromString("00000000-0000-7000-8000-000000000001"));
    private static final HoldId HOLD = new HoldId(UUID.fromString("00000000-0000-7000-8000-000000000002"));

    /** One instance of every permitted subclass; the count check below fails if a case is added. */
    private static List<LedgerException> everyCase() {
        return List.of(
                new LedgerException.AccountNotFound(ACCOUNT),
                new LedgerException.AccountAlreadyExists(ACCOUNT),
                new LedgerException.AccountNotOpen(ACCOUNT, Account.Status.FROZEN),
                new LedgerException.CurrencyMismatch(Currency.USD, Currency.EUR),
                new LedgerException.InsufficientFunds(ACCOUNT, 500, 1_000),
                new LedgerException.UnbalancedEntry("debits 10 != credits 9"),
                new LedgerException.InvalidAmount("amount must be positive"),
                new LedgerException.IdempotencyConflict("order-42"),
                new LedgerException.HoldNotFound(HOLD),
                new LedgerException.HoldNotPending(HOLD, Hold.Status.CAPTURED),
                new LedgerException.HoldExpired(HOLD),
                new LedgerException.CaptureExceedsHold(
                        HOLD, Money.of("10.00", Currency.USD), Money.of("10.01", Currency.USD)));
    }

    @Test
    void everyPermittedSubclassIsCovered() {
        assertThat(everyCase()).hasSize(LedgerException.class.getPermittedSubclasses().length);
    }

    @Test
    void codesAreDistinctLowerSnakeCaseBecauseClientsAndDocAnchorsDependOnThem() {
        List<String> codes = everyCase().stream().map(LedgerException::code).toList();

        assertThat(codes).doesNotHaveDuplicates();
        assertThat(codes).allMatch(code -> code.matches("[a-z]+(_[a-z]+)*"), "lower snake_case");
    }

    @Test
    void messagesNameTheResourceAndTheFiguresInvolved() {
        assertThat(new LedgerException.InsufficientFunds(ACCOUNT, 500, 1_000))
                .hasMessage("account " + ACCOUNT + " has 500 available, needs 1000");
        assertThat(new LedgerException.AccountNotOpen(ACCOUNT, Account.Status.CLOSED))
                .hasMessageEndingWith("is CLOSED");
        assertThat(new LedgerException.HoldNotPending(HOLD, Hold.Status.VOIDED))
                .hasMessageContaining(HOLD.toString())
                .hasMessageEndingWith("is already VOIDED");
        assertThat(new LedgerException.CaptureExceedsHold(
                        HOLD, Money.of("10.00", Currency.USD), Money.of("10.01", Currency.USD)))
                .hasMessageContaining("10.00 USD")
                .hasMessageContaining("10.01 USD");
        assertThat(new LedgerException.CurrencyMismatch(Currency.JPY, Currency.USD))
                .hasMessage("expected JPY but got USD");
    }
}
