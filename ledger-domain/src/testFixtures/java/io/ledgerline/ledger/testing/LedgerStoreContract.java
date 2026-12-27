package io.ledgerline.ledger.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.ledgerline.ledger.application.Commands.CaptureHold;
import io.ledgerline.ledger.application.Commands.Leg;
import io.ledgerline.ledger.application.Commands.PlaceHold;
import io.ledgerline.ledger.application.Commands.PostEntry;
import io.ledgerline.ledger.application.Commands.Transfer;
import io.ledgerline.ledger.application.LedgerService;
import io.ledgerline.ledger.application.Results;
import io.ledgerline.ledger.application.port.IdempotencyKey;
import io.ledgerline.ledger.application.port.LedgerStore;
import io.ledgerline.ledger.domain.Account;
import io.ledgerline.ledger.domain.AccountKind;
import io.ledgerline.ledger.domain.Currency;
import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.LedgerException;
import io.ledgerline.ledger.domain.Money;
import io.ledgerline.ledger.domain.Side;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Behaviour every {@link LedgerStore} adapter must have. The in-memory adapter and the Postgres
 * adapter each extend this class, so both are held to exactly the same rules.
 */
public abstract class LedgerStoreContract {

    protected MutableClock clock;
    protected LedgerService ledger;
    protected AccountId inflow;
    protected AccountId alice;
    protected AccountId bob;
    private int keySeq;

    /** A fresh, empty store for each test. */
    protected abstract LedgerStore newStore();

    @BeforeEach
    void setUpLedger() {
        clock = MutableClock.startingAt("2026-12-08T10:00:00Z");
        ledger = new LedgerService(newStore(), clock);
        inflow = open(Account.system(newId(), "bank-inflow", Currency.USD, AccountKind.ASSET));
        alice = open(Account.customerWallet(newId(), "alice", Currency.USD));
        bob = open(Account.customerWallet(newId(), "bob", Currency.USD));
    }

    protected AccountId open(Account account) {
        ledger.openAccount(account);
        return account.id();
    }

    protected static AccountId newId() {
        return new AccountId(UUID.randomUUID());
    }

    protected IdempotencyKey key() {
        return new IdempotencyKey("test", "k-" + (++keySeq));
    }

    protected static Money usd(String amount) {
        return Money.of(amount, Currency.USD);
    }

    protected void fund(AccountId account, String amount) {
        ledger.transfer(new Transfer(key(), inflow, account, usd(amount), "fund"));
    }

    protected Money available(AccountId account) {
        return ledger.balance(account).available();
    }

    @Test
    void transferMovesMoneyBetweenWallets() {
        fund(alice, "100.00");
        ledger.transfer(new Transfer(key(), alice, bob, usd("30.00"), "rent"));

        assertThat(available(alice)).isEqualTo(usd("70.00"));
        assertThat(available(bob)).isEqualTo(usd("30.00"));
        // The inflow account mirrors everything customers hold.
        assertThat(ledger.balance(inflow).posted()).isEqualTo(usd("100.00"));
    }

    @Test
    void walletCannotGoNegative() {
        fund(alice, "10.00");
        assertThatThrownBy(() -> ledger.transfer(new Transfer(key(), alice, bob, usd("10.01"), "")))
                .isInstanceOf(LedgerException.InsufficientFunds.class);
        assertThat(available(alice)).isEqualTo(usd("10.00"));
        assertThat(available(bob)).isEqualTo(usd("0.00"));
    }

    @Test
    void retryWithSameKeyReturnsOriginalEntryAndMovesMoneyOnce() {
        fund(alice, "50.00");
        Transfer pay = new Transfer(key(), alice, bob, usd("20.00"), "coffee");

        Results.Posted first = ledger.transfer(pay);
        Results.Posted retry = ledger.transfer(pay);

        assertThat(first.replayed()).isFalse();
        assertThat(retry.replayed()).isTrue();
        assertThat(retry.entryId()).isEqualTo(first.entryId());
        assertThat(available(bob)).isEqualTo(usd("20.00"));
    }

    @Test
    void reusingKeyWithDifferentBodyIsRejected() {
        fund(alice, "50.00");
        IdempotencyKey k = key();
        ledger.transfer(new Transfer(k, alice, bob, usd("20.00"), "coffee"));

        assertThatThrownBy(() -> ledger.transfer(new Transfer(k, alice, bob, usd("25.00"), "coffee")))
                .isInstanceOf(LedgerException.IdempotencyConflict.class);
        assertThat(available(bob)).isEqualTo(usd("20.00"));
    }

    @Test
    void failedRequestDoesNotConsumeItsKey() {
        IdempotencyKey k = key();
        assertThatThrownBy(() -> ledger.transfer(new Transfer(k, alice, bob, usd("5.00"), "")))
                .isInstanceOf(LedgerException.InsufficientFunds.class);
        fund(alice, "5.00");
        assertThat(ledger.transfer(new Transfer(k, alice, bob, usd("5.00"), "")).replayed()).isFalse();
    }

    @Test
    void currencyMustMatchAccount() {
        AccountId euroWallet = open(Account.customerWallet(newId(), "eve", Currency.EUR));
        assertThatThrownBy(() -> ledger.transfer(new Transfer(key(), inflow, euroWallet, usd("1.00"), "")))
                .isInstanceOf(LedgerException.CurrencyMismatch.class);
    }

    @Test
    void openingAnExistingAccountIsRejected() {
        assertThatThrownBy(() -> ledger.openAccount(Account.customerWallet(alice, "alice-again", Currency.USD)))
                .isInstanceOf(LedgerException.AccountAlreadyExists.class);
    }

    @Test
    void frozenAccountRejectsPostings() {
        AccountId frozen = newId();
        ledger.openAccount(new Account(frozen, "mallory", Currency.USD, AccountKind.LIABILITY,
                io.ledgerline.ledger.domain.BalancePolicy.nonNegative(), Account.Status.FROZEN));
        assertThatThrownBy(() -> ledger.transfer(new Transfer(key(), inflow, frozen, usd("1.00"), "")))
                .isInstanceOf(LedgerException.AccountNotOpen.class);
    }

    @Test
    void multiLegFxEntryBalancesPerCurrency() {
        AccountId usdClearing = open(Account.system(newId(), "fx-usd", Currency.USD, AccountKind.ASSET));
        AccountId eurClearing = open(Account.system(newId(), "fx-eur", Currency.EUR, AccountKind.ASSET));
        AccountId eve = open(Account.customerWallet(newId(), "eve", Currency.EUR));
        fund(alice, "100.00");

        ledger.post(new PostEntry(key(), List.of(
                new Leg(alice, Side.DEBIT, usd("100.00")),
                new Leg(usdClearing, Side.CREDIT, usd("100.00")),
                new Leg(eurClearing, Side.DEBIT, Money.of("92.00", Currency.EUR)),
                new Leg(eve, Side.CREDIT, Money.of("92.00", Currency.EUR))), "fx"));

        assertThat(available(alice)).isEqualTo(usd("0.00"));
        assertThat(available(eve)).isEqualTo(Money.of("92.00", Currency.EUR));
    }

    @Test
    void holdReducesAvailableButNotPosted() {
        fund(alice, "50.00");
        ledger.placeHold(new PlaceHold(key(), alice, usd("40.00"), Duration.ofMinutes(5)));

        Results.Balance balance = ledger.balance(alice);
        assertThat(balance.posted()).isEqualTo(usd("50.00"));
        assertThat(balance.held()).isEqualTo(usd("40.00"));
        assertThat(balance.available()).isEqualTo(usd("10.00"));
        assertThatThrownBy(() -> ledger.transfer(new Transfer(key(), alice, bob, usd("10.01"), "")))
                .isInstanceOf(LedgerException.InsufficientFunds.class);
    }

    @Test
    void partialCaptureMovesCapturedAmountAndReleasesRemainder() {
        fund(alice, "50.00");
        var hold = ledger.placeHold(new PlaceHold(key(), alice, usd("40.00"), Duration.ofMinutes(5)));

        ledger.captureHold(new CaptureHold(key(), hold.holdId(), bob, Optional.of(usd("30.00"))));

        assertThat(ledger.balance(alice).held()).isEqualTo(usd("0.00"));
        assertThat(available(alice)).isEqualTo(usd("20.00"));
        assertThat(available(bob)).isEqualTo(usd("30.00"));
    }

    @Test
    void holdCannotBeCapturedTwice() {
        fund(alice, "50.00");
        var hold = ledger.placeHold(new PlaceHold(key(), alice, usd("40.00"), Duration.ofMinutes(5)));
        ledger.captureHold(new CaptureHold(key(), hold.holdId(), bob, Optional.empty()));

        assertThatThrownBy(() -> ledger.captureHold(new CaptureHold(key(), hold.holdId(), bob, Optional.empty())))
                .isInstanceOf(LedgerException.HoldNotPending.class);
        assertThat(available(bob)).isEqualTo(usd("40.00"));
    }

    @Test
    void captureCannotExceedHold() {
        fund(alice, "50.00");
        var hold = ledger.placeHold(new PlaceHold(key(), alice, usd("10.00"), Duration.ofMinutes(5)));
        assertThatThrownBy(() -> ledger.captureHold(new CaptureHold(key(), hold.holdId(), bob, Optional.of(usd("10.01")))))
                .isInstanceOf(LedgerException.CaptureExceedsHold.class);
    }

    @Test
    void expiredHoldStopsReservingFundsAndCannotBeCaptured() {
        fund(alice, "50.00");
        var hold = ledger.placeHold(new PlaceHold(key(), alice, usd("50.00"), Duration.ofMinutes(5)));
        clock.advance(Duration.ofMinutes(5));

        assertThat(available(alice)).isEqualTo(usd("50.00"));
        assertThatThrownBy(() -> ledger.captureHold(new CaptureHold(key(), hold.holdId(), bob, Optional.empty())))
                .isInstanceOf(LedgerException.HoldExpired.class);
    }

    /** Expiry is exclusive: a hold is still capturable right up to, but not at, its expiry instant. */
    @Test
    void holdCanBeCapturedJustBeforeItExpires() {
        fund(alice, "50.00");
        var hold = ledger.placeHold(new PlaceHold(key(), alice, usd("50.00"), Duration.ofMinutes(5)));
        clock.advance(Duration.ofMinutes(5).minusSeconds(1));

        assertThat(available(alice)).isEqualTo(usd("0.00"));
        ledger.captureHold(new CaptureHold(key(), hold.holdId(), bob, Optional.empty()));

        assertThat(ledger.balance(alice).posted()).isEqualTo(usd("0.00"));
        assertThat(available(bob)).isEqualTo(usd("50.00"));
    }

    @Test
    void voidIsIdempotent() {
        fund(alice, "50.00");
        var hold = ledger.placeHold(new PlaceHold(key(), alice, usd("50.00"), Duration.ofMinutes(5)));
        ledger.voidHold(hold.holdId());
        ledger.voidHold(hold.holdId());
        assertThat(available(alice)).isEqualTo(usd("50.00"));
    }

    /**
     * Many threads move money between a handful of wallets in both directions at once. Without
     * ordered locking this deadlocks; without the balance check under lock it overdraws.
     */
    @Test
    void concurrentTransfersNeitherDeadlockNorOverdraw() throws Exception {
        List<AccountId> wallets = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            AccountId w = open(Account.customerWallet(newId(), "w" + i, Currency.USD));
            fund(w, "100.00");
            wallets.add(w);
        }
        int threads = 8;
        int perThread = 400;
        AtomicInteger posted = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int thread = t;
                futures.add(pool.submit(() -> {
                    start.await();
                    ThreadLocalRandom rnd = ThreadLocalRandom.current();
                    for (int i = 0; i < perThread; i++) {
                        AccountId from = wallets.get(rnd.nextInt(wallets.size()));
                        AccountId to = wallets.get(rnd.nextInt(wallets.size()));
                        if (from.equals(to)) {
                            continue;
                        }
                        try {
                            ledger.transfer(new Transfer(new IdempotencyKey("c" + thread, "t" + i), from, to,
                                    Money.ofMinor(1 + rnd.nextInt(5_000), Currency.USD), ""));
                            posted.incrementAndGet();
                        } catch (LedgerException.InsufficientFunds expected) {
                            // fine: the check refused an overdraft
                        }
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(60, java.util.concurrent.TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        long total = 0;
        for (AccountId w : wallets) {
            Money balance = ledger.balance(w).posted();
            assertThat(balance.isNegative()).as("wallet %s overdrawn", w).isFalse();
            total += balance.minor();
        }
        assertThat(total).isEqualTo(8 * 100_00);
        assertThat(posted.get()).isPositive();
    }
}
