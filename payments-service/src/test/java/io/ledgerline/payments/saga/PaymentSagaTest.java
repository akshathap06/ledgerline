package io.ledgerline.payments.saga;

import static org.assertj.core.api.Assertions.assertThat;

import io.ledgerline.ledger.domain.Account;
import io.ledgerline.ledger.domain.AccountKind;
import io.ledgerline.ledger.domain.BalancePolicy;
import io.ledgerline.ledger.domain.Currency;
import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.LedgerAudit;
import io.ledgerline.ledger.domain.Money;
import io.ledgerline.ledger.testing.MutableClock;
import io.ledgerline.payments.saga.Payment.State;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PaymentSagaTest {

    MutableClock clock;
    LedgerFake ledger;
    FxFake fx;
    InMemoryPaymentStore store;
    Payments payments;
    SagaEngine engine;

    UUID alice;
    UUID bobUsd;
    UUID bobEur;

    @BeforeEach
    void setUp() {
        clock = MutableClock.startingAt("2026-12-08T10:00:00Z");
        ledger = new LedgerFake(clock);
        fx = new FxFake(clock, Duration.ofSeconds(30));
        store = new InMemoryPaymentStore();
        engine = new SagaEngine(store, new PaymentSaga(ledger, fx), clock, "worker-1", 5,
                Duration.ofMillis(200), Duration.ofSeconds(30), () -> 1.0);
        payments = new Payments(store, engine, clock, UUID::randomUUID);
        alice = ledger.openWallet("alice", Currency.USD, "500.00");
        bobUsd = ledger.openWallet("bob", Currency.USD, null);
        bobEur = ledger.openWallet("bob-eur", Currency.EUR, null);
    }

    private Payment pay(String key, UUID from, UUID to, long minor, Currency source, Currency target) {
        return payments.submit(new Payments.Submit("test", key, from, to, minor, source, target)).payment();
    }

    private void assertBooksBalance() {
        var report = LedgerAudit.run(ledger.store.journal(), ledger.store.accounts(), ledger.store::cachedBalance);
        assertThat(report.violations()).isEmpty();
    }

    @Test
    void sameCurrencyPaymentCompletesInOneSynchronousDrive() {
        Payment p = pay("p1", alice, bobUsd, 120_00, Currency.USD, Currency.USD);

        assertThat(p.state()).isEqualTo(State.COMPLETED);
        assertThat(ledger.balance(alice)).isEqualTo(Money.of("380.00", Currency.USD));
        assertThat(ledger.balance(bobUsd)).isEqualTo(Money.of("120.00", Currency.USD));
        assertThat(ledger.held(alice).isZero()).isTrue();
        assertBooksBalance();
    }

    @Test
    void crossCurrencyPaymentSettlesThroughClearingAccounts() {
        Payment p = pay("p2", alice, bobEur, 100_00, Currency.USD, Currency.EUR);

        assertThat(p.state()).isEqualTo(State.COMPLETED);
        assertThat(p.targetMinor()).isEqualTo(92_00);
        assertThat(ledger.balance(alice)).isEqualTo(Money.of("400.00", Currency.USD));
        assertThat(ledger.balance(bobEur)).isEqualTo(Money.of("92.00", Currency.EUR));
        assertThat(store.transitions).extracting(InMemoryPaymentStore.TransitionRecord::to)
                .containsExactly(State.HELD, State.QUOTED, State.CAPTURED, State.COMPLETED);
        assertBooksBalance();
    }

    @Test
    void resubmittingTheSameKeyReturnsTheSamePaymentAndChargesOnce() {
        Payment first = pay("p3", alice, bobUsd, 10_00, Currency.USD, Currency.USD);
        Payment again = pay("p3", alice, bobUsd, 10_00, Currency.USD, Currency.USD);

        assertThat(again.id()).isEqualTo(first.id());
        assertThat(payments.submit(new Payments.Submit("test", "p3", alice, bobUsd, 10_00, Currency.USD, Currency.USD)).replayed()).isTrue();
        assertThat(ledger.balance(bobUsd)).isEqualTo(Money.of("10.00", Currency.USD));
    }

    @Test
    void insufficientFundsFailsWithoutTouchingAnyBalance() {
        Payment p = pay("p4", alice, bobUsd, 999_00, Currency.USD, Currency.USD);

        assertThat(p.state()).isEqualTo(State.FAILED);
        assertThat(p.failure()).isEqualTo("insufficient_funds");
        assertThat(ledger.balance(alice)).isEqualTo(Money.of("500.00", Currency.USD));
    }

    @Test
    void fxOutageIsRetriedWithBackoffThenCompletes() {
        fx.down = true;
        Payment p = pay("p5", alice, bobEur, 50_00, Currency.USD, Currency.EUR);
        assertThat(p.state()).isEqualTo(State.HELD);
        assertThat(p.attempts()).isEqualTo(1);
        assertThat(ledger.held(alice)).isEqualTo(Money.of("50.00", Currency.USD));

        fx.down = false;
        clock.advance(Duration.ofSeconds(1));
        assertThat(engine.drive(p.id()).state()).isEqualTo(State.COMPLETED);
        assertThat(ledger.held(alice).isZero()).isTrue();
        assertBooksBalance();
    }

    @Test
    void persistentFxOutageReleasesTheHold() {
        fx.down = true;
        Payment p = pay("p6", alice, bobEur, 50_00, Currency.USD, Currency.EUR);
        for (int i = 0; i < 10 && !p.state().terminal(); i++) {
            clock.advance(Duration.ofMinutes(1));
            p = engine.drive(p.id());
        }
        assertThat(p.state()).isEqualTo(State.FAILED);
        assertThat(p.failure()).isEqualTo("retries_exhausted");
        assertThat(ledger.held(alice).isZero()).isTrue();
        assertThat(ledger.balance(alice)).isEqualTo(Money.of("500.00", Currency.USD));
    }

    @Test
    void expiredQuoteIsReplacedBeforeCapture() {
        Payment p = Payment.create(UUID.randomUUID(), "test", "p7", "fp", alice, bobEur, 10_00, Currency.USD, Currency.EUR, clock.instant());
        store.insertIfAbsent(p);
        PaymentSaga saga = new PaymentSaga(ledger, fx);
        Payment held = store.save(saga.step(p, clock.instant()).next(), State.PENDING, "").orElseThrow();
        Payment quoted = store.save(saga.step(held, clock.instant()).next(), State.HELD, "").orElseThrow();

        clock.advance(Duration.ofSeconds(31)); // quote dies while the payment sits in QUOTED
        Payment done = engine.drive(quoted.id());

        assertThat(done.state()).isEqualTo(State.COMPLETED);
        assertThat(done.requotes()).isEqualTo(1);
        assertThat(fx.created).isEqualTo(2);
        assertBooksBalance();
    }

    @Test
    void settlementRefusedAfterCaptureIsRefundedToThePayer() {
        UUID frozen = UUID.randomUUID();
        ledger.ledger.openAccount(new Account(new AccountId(frozen), "frozen", Currency.EUR, AccountKind.LIABILITY,
                BalancePolicy.nonNegative(), Account.Status.FROZEN));

        Payment p = pay("p8", alice, frozen, 70_00, Currency.USD, Currency.EUR);

        assertThat(p.state()).isEqualTo(State.FAILED);
        assertThat(store.transitions).extracting(InMemoryPaymentStore.TransitionRecord::to)
                .containsExactly(State.HELD, State.QUOTED, State.CAPTURED, State.REVERSING, State.FAILED);
        assertThat(ledger.balance(alice)).isEqualTo(Money.of("500.00", Currency.USD));
        assertBooksBalance();
    }
}
