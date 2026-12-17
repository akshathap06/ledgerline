package io.ledgerline.payments.saga;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.ledgerline.ledger.domain.Currency;
import java.time.Instant;
import java.util.EnumSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PaymentTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
    private static final UUID PAYER = UUID.fromString("00000000-0000-7000-8000-000000000001");
    private static final UUID PAYEE = UUID.fromString("00000000-0000-7000-8000-000000000002");

    private static Payment pending(Currency source, Currency target) {
        return Payment.create(UUID.randomUUID(), "client", "key", "fp", PAYER, PAYEE, 1_000, source, target, T0);
    }

    @Test
    void createStartsPendingWithNoStepOutputsAndVersionZero() {
        Payment p = pending(Currency.USD, Currency.USD);

        assertThat(p.state()).isEqualTo(Payment.State.PENDING);
        assertThat(p.holdId()).isNull();
        assertThat(p.quoteId()).isNull();
        assertThat(p.targetMinor()).isNull();
        assertThat(p.failure()).isNull();
        assertThat(p.version()).isZero();
        assertThat(p.attempts()).isZero();
        assertThat(p.nextAttemptAt()).isEqualTo(T0);
    }

    @Test
    void createRejectsNonPositiveAmountsAndSelfPayments() {
        assertThatThrownBy(() -> Payment.create(UUID.randomUUID(), "c", "k", "f", PAYER, PAYEE, 0,
                Currency.USD, Currency.USD, T0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Payment.create(UUID.randomUUID(), "c", "k", "f", PAYER, PAYER, 1,
                Currency.USD, Currency.USD, T0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void onlyCompletedFailedAndManualReviewAreTerminal() {
        EnumSet<Payment.State> terminal = EnumSet.noneOf(Payment.State.class);
        for (Payment.State s : Payment.State.values()) {
            if (s.terminal()) {
                terminal.add(s);
            }
        }
        assertThat(terminal).containsExactlyInAnyOrder(
                Payment.State.COMPLETED, Payment.State.FAILED, Payment.State.MANUAL_REVIEW);
    }

    @Test
    void crossCurrencyComparesSourceAndTarget() {
        assertThat(pending(Currency.USD, Currency.USD).crossCurrency()).isFalse();
        assertThat(pending(Currency.USD, Currency.JPY).crossCurrency()).isTrue();
    }

    @Test
    void transitionResetsAttemptsButRetryCountsThem() {
        Instant later = T0.plusSeconds(5);
        Payment retried = pending(Currency.USD, Currency.USD).retryAt(later, T0).retryAt(later, T0);
        assertThat(retried.attempts()).isEqualTo(2);
        assertThat(retried.nextAttemptAt()).isEqualTo(later);

        Payment moved = retried.to(Payment.State.HELD, later);
        assertThat(moved.state()).isEqualTo(Payment.State.HELD);
        assertThat(moved.attempts()).isZero();
        assertThat(moved.updatedAt()).isEqualTo(later);
        assertThat(moved.createdAt()).isEqualTo(T0);
    }

    @Test
    void requoteClearsTheQuoteAndCountsTheRequote() {
        Payment requoted = pending(Currency.USD, Currency.EUR).withQuote("q-1", 920).requoted();

        assertThat(requoted.quoteId()).isNull();
        assertThat(requoted.targetMinor()).isNull();
        assertThat(requoted.requotes()).isEqualTo(1);
    }

    @Test
    void bumpVersionChangesOnlyTheVersion() {
        Payment p = pending(Currency.USD, Currency.USD).withHold(UUID.randomUUID());

        Payment bumped = p.bumpVersion();

        assertThat(bumped.version()).isEqualTo(p.version() + 1);
        assertThat(bumped).usingRecursiveComparison().ignoringFields("version").isEqualTo(p);
    }
}
