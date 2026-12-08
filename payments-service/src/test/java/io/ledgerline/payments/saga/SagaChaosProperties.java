package io.ledgerline.payments.saga;

import static org.assertj.core.api.Assertions.assertThat;

import io.ledgerline.ledger.domain.Currency;
import io.ledgerline.ledger.domain.LedgerAudit;
import io.ledgerline.ledger.testing.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;

/**
 * The headline guarantee, tested under hostile conditions: every ledger call can fail before it
 * reaches the ledger, or worse, succeed and then lose its response; and the saga process can
 * crash between a ledger write and recording it. After everything settles:
 *
 * <ul>
 *   <li>every payment ends COMPLETED or FAILED, never stuck and never in MANUAL_REVIEW;
 *   <li>each wallet's balance equals its opening balance, minus what it paid in completed
 *       payments, plus what it received; so nothing was charged twice, lost, or half-applied;
 *   <li>no holds are left reserving funds, and the ledger audit is clean.
 * </ul>
 */
class SagaChaosProperties {

    /** Simulates the saga process dying: thrown from the store, it unwinds the engine mid-drive. */
    static final class ProcessCrash extends RuntimeException {
        private static final long serialVersionUID = 1L;

        ProcessCrash() {
            super("process crashed", null, false, false);
        }
    }

    /** Ledger port that fails before the call, or after it (the call committed, the reply was lost). */
    static final class FlakyLedger implements Ports.Ledger {
        private final Ports.Ledger real;
        private final Random random;
        private final int failPercent;
        int lostResponses;

        FlakyLedger(Ports.Ledger real, Random random, int failPercent) {
            this.real = real;
            this.random = random;
            this.failPercent = failPercent;
        }

        private <T> T flaky(java.util.function.Supplier<T> call) {
            if (random.nextInt(100) < failPercent) {
                throw new StepFailure.Transient("connection refused", null);
            }
            T result = call.get();
            if (random.nextInt(100) < failPercent) {
                lostResponses++;
                throw new StepFailure.Transient("read timed out after commit", null);
            }
            return result;
        }

        @Override
        public UUID placeHold(String key, UUID account, long minor, Currency currency, Duration ttl) {
            return flaky(() -> real.placeHold(key, account, minor, currency, ttl));
        }

        @Override
        public void captureHold(String key, UUID hold, UUID destination, long minor, Currency currency) {
            flaky(() -> {
                real.captureHold(key, hold, destination, minor, currency);
                return null;
            });
        }

        @Override
        public void post(String key, List<Ports.Leg> legs, String description) {
            flaky(() -> {
                real.post(key, legs, description);
                return null;
            });
        }

        @Override
        public void voidHold(UUID hold) {
            flaky(() -> {
                real.voidHold(hold);
                return null;
            });
        }

        @Override
        public UUID clearingAccount(Currency currency) {
            return real.clearingAccount(currency);
        }
    }

    /** Store that sometimes "crashes the process" instead of saving a transition. */
    static final class CrashingStore implements Ports.Store {
        private final InMemoryPaymentStore real;
        private final Random random;
        private final int crashPercent;

        CrashingStore(InMemoryPaymentStore real, Random random, int crashPercent) {
            this.real = real;
            this.random = random;
            this.crashPercent = crashPercent;
        }

        @Override
        public Payment insertIfAbsent(Payment payment) {
            return real.insertIfAbsent(payment);
        }

        @Override
        public Optional<Payment> find(UUID id) {
            return real.find(id);
        }

        @Override
        public Optional<Payment> save(Payment next, Payment.State from, String detail) {
            if (random.nextInt(100) < crashPercent) {
                throw new ProcessCrash();
            }
            return real.save(next, from, detail);
        }

        @Override
        public Optional<Payment> lease(UUID id, String owner, Instant now, Duration length) {
            return real.lease(id, owner, now, length);
        }

        @Override
        public void release(UUID id, String owner) {
            // A crashed process never releases its lease; it simply expires. Only release on clean exits.
            real.release(id, owner);
        }

        @Override
        public List<UUID> due(Instant now, int limit) {
            return real.due(now, limit);
        }
    }

    @Property(tries = 150)
    void exactlyOnceMoneyMovementDespiteFailuresAndCrashes(
            @ForAll @IntRange(min = 0, max = 30) int failPercent,
            @ForAll @IntRange(min = 0, max = 25) int crashPercent,
            @ForAll @IntRange(min = 1, max = 12) int paymentCount,
            @ForAll long seed) {

        Random random = new Random(seed);
        MutableClock clock = MutableClock.startingAt("2026-12-08T10:00:00Z");
        LedgerFake ledger = new LedgerFake(clock);
        FxFake fx = new FxFake(clock, Duration.ofSeconds(30));
        FlakyLedger flaky = new FlakyLedger(ledger, random, failPercent);
        InMemoryPaymentStore realStore = new InMemoryPaymentStore();
        CrashingStore store = new CrashingStore(realStore, random, crashPercent);

        List<UUID> usd = new ArrayList<>();
        List<UUID> eur = new ArrayList<>();
        Map<UUID, Long> opening = new HashMap<>();
        for (int i = 0; i < 3; i++) {
            UUID u = ledger.openWallet("u" + i, Currency.USD, "200.00");
            UUID e = ledger.openWallet("e" + i, Currency.EUR, "200.00");
            usd.add(u);
            eur.add(e);
            opening.put(u, 200_00L);
            opening.put(e, 200_00L);
        }

        int[] workerSeq = {0};
        java.util.function.Supplier<SagaEngine> newWorker = () -> new SagaEngine(store, new PaymentSaga(flaky, fx), clock,
                "worker-" + (workerSeq[0]++), 50, Duration.ofMillis(100), Duration.ofSeconds(5), random::nextDouble);
        Payments payments = new Payments(store, newWorker.get(), clock, UUID::randomUUID);

        for (int i = 0; i < paymentCount; i++) {
            boolean fromUsd = random.nextBoolean();
            boolean toUsd = random.nextBoolean();
            UUID payer = (fromUsd ? usd : eur).get(random.nextInt(3));
            UUID payee = (toUsd ? usd : eur).get(random.nextInt(3));
            if (payer.equals(payee)) {
                continue;
            }
            long amount = 1 + random.nextInt(150_00); // some exceed balances and must fail cleanly
            try {
                payments.submit(new Payments.Submit("chaos", "pay-" + i, payer, payee, amount,
                        fromUsd ? Currency.USD : Currency.EUR, toUsd ? Currency.USD : Currency.EUR));
            } catch (ProcessCrash crashed) {
                // the background worker below will pick it up
            }
        }

        // Background recovery: fresh workers keep polling until every payment is terminal.
        for (int round = 0; round < 500 && realStore.all().stream().anyMatch(p -> !p.state().terminal()); round++) {
            clock.advance(Duration.ofSeconds(31)); // past backoff and past any dead worker's lease
            SagaEngine worker = newWorker.get();
            for (UUID id : realStore.due(clock.instant(), 100)) {
                try {
                    worker.drive(id);
                } catch (ProcessCrash crashed) {
                    // next round
                }
            }
        }

        List<Payment> all = realStore.all();
        assertThat(all).allSatisfy(p -> assertThat(p.state()).isIn(Payment.State.COMPLETED, Payment.State.FAILED));

        Map<UUID, Long> expected = new HashMap<>(opening);
        for (Payment p : all) {
            if (p.state() == Payment.State.COMPLETED) {
                expected.merge(p.payer(), -p.sourceMinor(), Long::sum);
                expected.merge(p.payee(), p.targetMinor(), Long::sum);
            }
        }
        expected.forEach((wallet, balance) -> {
            assertThat(ledger.balance(wallet).minor()).as("balance of wallet %s", wallet).isEqualTo(balance);
            assertThat(ledger.held(wallet).isZero()).as("holds left on %s", wallet).isTrue();
        });
        assertThat(LedgerAudit.run(ledger.store.journal(), ledger.store.accounts(), ledger.store::cachedBalance).violations()).isEmpty();
    }
}
