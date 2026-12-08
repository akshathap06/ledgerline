package io.ledgerline.ledger.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.ledgerline.ledger.adapter.memory.InMemoryLedgerStore;
import io.ledgerline.ledger.application.Commands.CaptureHold;
import io.ledgerline.ledger.application.Commands.PlaceHold;
import io.ledgerline.ledger.application.Commands.Transfer;
import io.ledgerline.ledger.application.port.IdempotencyKey;
import io.ledgerline.ledger.domain.Account;
import io.ledgerline.ledger.domain.AccountKind;
import io.ledgerline.ledger.domain.Currency;
import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.Ids.HoldId;
import io.ledgerline.ledger.domain.LedgerAudit;
import io.ledgerline.ledger.domain.LedgerEvent;
import io.ledgerline.ledger.domain.LedgerException;
import io.ledgerline.ledger.domain.Money;
import io.ledgerline.ledger.testing.MutableClock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.Size;

/**
 * Property-based tests: jqwik generates thousands of random operation sequences, including
 * retries, key reuse, holds, captures, voids, clock jumps and crashes injected just before
 * commit, and the ledger's invariants are checked after every sequence. When a property fails,
 * jqwik shrinks the sequence to the shortest one that still breaks it.
 */
class LedgerInvariantProperties {

    private static final int WALLETS = 5;

    sealed interface Op {}

    record Pay(int from, int to, long cents, int keySlot) implements Op {}

    record Hold(int wallet, long cents, int keySlot) implements Op {}

    record Capture(int holdIndex, int to, int percent, int keySlot) implements Op {}

    record Release(int holdIndex) implements Op {}

    record Tick(int seconds) implements Op {}

    record Crash() implements Op {}

    @Property(tries = 400)
    void moneyIsConservedAndBooksAlwaysBalance(@ForAll("ops") @Size(max = 120) List<Op> ops) {
        InMemoryLedgerStore store = new InMemoryLedgerStore();
        MutableClock clock = MutableClock.startingAt("2026-12-08T10:00:00Z");
        LedgerService ledger = new LedgerService(store, clock);

        AccountId inflow = new AccountId(UUID.randomUUID());
        ledger.openAccount(Account.system(inflow, "inflow", Currency.USD, AccountKind.ASSET));
        List<AccountId> wallets = new ArrayList<>();
        for (int i = 0; i < WALLETS; i++) {
            AccountId w = new AccountId(UUID.randomUUID());
            ledger.openAccount(Account.customerWallet(w, "w" + i, Currency.USD));
            ledger.transfer(new Transfer(new IdempotencyKey("seed", "w" + i), inflow, w, Money.ofMinor(10_000, Currency.USD), "seed"));
            wallets.add(w);
        }

        List<HoldId> holds = new ArrayList<>();
        boolean[] crashNext = {false};
        store.setCommitHook(() -> {
            if (crashNext[0]) {
                crashNext[0] = false;
                throw new SimulatedCrash();
            }
        });

        for (Op op : ops) {
            try {
                switch (op) {
                    case Pay p when p.from() != p.to() -> ledger.transfer(new Transfer(new IdempotencyKey("p", "k" + p.keySlot()),
                            wallets.get(p.from()), wallets.get(p.to()), Money.ofMinor(p.cents(), Currency.USD), ""));
                    case Pay p -> { }
                    case Hold h -> holds.add(ledger.placeHold(new PlaceHold(new IdempotencyKey("h", "k" + h.keySlot()),
                            wallets.get(h.wallet()), Money.ofMinor(h.cents(), Currency.USD), Duration.ofSeconds(60))).holdId());
                    case Capture c when !holds.isEmpty() -> {
                        HoldId id = holds.get(c.holdIndex() % holds.size());
                        long held = store.findHold(id).orElseThrow().amount().minor();
                        long amount = Math.max(1, held * c.percent() / 100);
                        ledger.captureHold(new CaptureHold(new IdempotencyKey("c", "k" + c.keySlot()), id,
                                wallets.get(c.to()), Optional.of(Money.ofMinor(amount, Currency.USD))));
                    }
                    case Capture c -> { }
                    case Release v when !holds.isEmpty() -> ledger.voidHold(holds.get(v.holdIndex() % holds.size()));
                    case Release v -> { }
                    case Tick t -> clock.advance(Duration.ofSeconds(t.seconds()));
                    case Crash c -> crashNext[0] = true;
                }
            } catch (LedgerException | SimulatedCrash | IllegalArgumentException refused) {
                // Refusals and crashes are allowed; what matters is the state they leave behind.
            }
        }

        store.setCommitHook(null); // disarm any crash still pending so the checks below can read
        LedgerAudit.Report report = LedgerAudit.run(store.journal(), store.accounts(), store::cachedBalance);
        assertThat(report.violations()).isEmpty();

        long customerMoney = wallets.stream().mapToLong(store::cachedBalance).sum();
        assertThat(customerMoney).as("transfers only move money between wallets").isEqualTo(WALLETS * 10_000L);
        assertThat(store.cachedBalance(inflow)).isEqualTo(customerMoney);

        long entryEvents = store.outbox().stream().filter(e -> e instanceof LedgerEvent.EntryPosted).count();
        assertThat(entryEvents).as("exactly one outbox event per committed entry").isEqualTo(store.journal().size());

        for (AccountId w : wallets) {
            var balance = ledger.balance(w);
            assertThat(balance.available().isNegative()).as("available balance of %s", w).isFalse();
        }
    }

    @Provide
    Arbitrary<List<Op>> ops() {
        Arbitrary<Integer> wallet = Arbitraries.integers().between(0, WALLETS - 1);
        Arbitrary<Long> cents = Arbitraries.longs().between(1, 12_000);
        Arbitrary<Integer> keySlot = Arbitraries.integers().between(0, 40); // small range forces key reuse
        Arbitrary<Op> pay = Combinators.combine(wallet, wallet, cents, keySlot).as(Pay::new);
        Arbitrary<Op> hold = Combinators.combine(wallet, cents, keySlot).as(Hold::new);
        Arbitrary<Op> capture = Combinators.combine(Arbitraries.integers().between(0, 50), wallet,
                Arbitraries.integers().between(1, 100), keySlot).as(Capture::new);
        Arbitrary<Op> voidOp = Arbitraries.integers().between(0, 50).map(Release::new);
        Arbitrary<Op> tick = Arbitraries.integers().between(1, 90).map(Tick::new);
        Arbitrary<Op> crash = Arbitraries.just(new Crash());
        return Arbitraries.frequencyOf(
                net.jqwik.api.Tuple.of(10, pay),
                net.jqwik.api.Tuple.of(3, hold),
                net.jqwik.api.Tuple.of(3, capture),
                net.jqwik.api.Tuple.of(1, voidOp),
                net.jqwik.api.Tuple.of(2, tick),
                net.jqwik.api.Tuple.of(2, crash)).list();
    }

    static final class SimulatedCrash extends RuntimeException {
        private static final long serialVersionUID = 1L;

        SimulatedCrash() {
            super("simulated crash before commit", null, false, false);
        }
    }
}
