package io.ledgerline.ledger.service.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.ledgerline.ledger.domain.Account;
import io.ledgerline.ledger.domain.Currency;
import io.ledgerline.ledger.domain.Hold;
import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.Ids.HoldId;
import io.ledgerline.ledger.domain.LedgerException;
import io.ledgerline.ledger.domain.Money;
import java.net.URI;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.ProblemDetail;

/** Pins the HTTP status and problem body each ledger refusal maps to. */
class ProblemDetailsTest {

    private static final AccountId ACCOUNT = new AccountId(UUID.fromString("00000000-0000-7000-8000-000000000001"));
    private static final HoldId HOLD = new HoldId(UUID.fromString("00000000-0000-7000-8000-000000000002"));

    private final ProblemDetails advice = new ProblemDetails();

    @Test
    void missingResourcesAreNotFound() {
        assertThat(status(new LedgerException.AccountNotFound(ACCOUNT))).isEqualTo(404);
        assertThat(status(new LedgerException.HoldNotFound(HOLD))).isEqualTo(404);
    }

    @Test
    void stateConflictsAreConflict() {
        assertThat(status(new LedgerException.AccountAlreadyExists(ACCOUNT))).isEqualTo(409);
        assertThat(status(new LedgerException.AccountNotOpen(ACCOUNT, Account.Status.FROZEN))).isEqualTo(409);
        assertThat(status(new LedgerException.HoldNotPending(HOLD, Hold.Status.CAPTURED))).isEqualTo(409);
        assertThat(status(new LedgerException.HoldExpired(HOLD))).isEqualTo(409);
    }

    @Test
    void semanticallyInvalidRequestsAreUnprocessable() {
        assertThat(status(new LedgerException.IdempotencyConflict("order-42"))).isEqualTo(422);
        assertThat(status(new LedgerException.InsufficientFunds(ACCOUNT, 500, 1_000))).isEqualTo(422);
        assertThat(status(new LedgerException.CurrencyMismatch(Currency.USD, Currency.EUR))).isEqualTo(422);
        assertThat(status(new LedgerException.InvalidAmount("amount must be positive"))).isEqualTo(422);
        assertThat(status(new LedgerException.UnbalancedEntry("debits 10 != credits 9"))).isEqualTo(422);
        assertThat(status(new LedgerException.CaptureExceedsHold(
                        HOLD, Money.of("10.00", Currency.USD), Money.of("10.01", Currency.USD))))
                .isEqualTo(422);
    }

    @Test
    void ledgerProblemCarriesCodeAsTitlePropertyAndDocsAnchor() {
        LedgerException e = new LedgerException.HoldExpired(HOLD);

        ProblemDetail problem = advice.ledger(e);

        assertThat(problem.getTitle()).isEqualTo(e.code());
        assertThat(problem.getDetail()).isEqualTo(e.getMessage());
        assertThat(problem.getProperties()).containsEntry("code", e.code());
        assertThat(problem.getType())
                .isEqualTo(URI.create("https://github.com/akshathap06/ledgerline/blob/main/docs/errors.md#" + e.code()));
    }

    @Test
    void illegalArgumentIsBadRequestWithInvalidRequestCode() {
        ProblemDetail problem = advice.badRequest(new IllegalArgumentException("currency must be ISO 4217"));

        assertThat(problem.getStatus()).isEqualTo(400);
        assertThat(problem.getTitle()).isEqualTo("invalid_request");
        assertThat(problem.getDetail()).isEqualTo("currency must be ISO 4217");
        assertThat(problem.getProperties()).containsEntry("code", "invalid_request");
        assertThat(problem.getType().getFragment()).isEqualTo("invalid_request");
    }

    private int status(LedgerException e) {
        return advice.ledger(e).getStatus();
    }
}
