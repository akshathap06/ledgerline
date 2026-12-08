package io.ledgerline.ledger.application;

import io.ledgerline.ledger.application.Commands.CaptureHold;
import io.ledgerline.ledger.application.Commands.Command;
import io.ledgerline.ledger.application.Commands.Leg;
import io.ledgerline.ledger.application.Commands.PlaceHold;
import io.ledgerline.ledger.application.Commands.PostEntry;
import io.ledgerline.ledger.application.Commands.Transfer;
import io.ledgerline.ledger.application.port.IdempotencyRecord;
import io.ledgerline.ledger.application.port.LedgerStore;
import io.ledgerline.ledger.application.port.LedgerTx;
import io.ledgerline.ledger.domain.Account;
import io.ledgerline.ledger.domain.Hold;
import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.Ids.EntryId;
import io.ledgerline.ledger.domain.Ids.HoldId;
import io.ledgerline.ledger.domain.JournalEntry;
import io.ledgerline.ledger.domain.LedgerEvent;
import io.ledgerline.ledger.domain.LedgerException;
import io.ledgerline.ledger.domain.Money;
import io.ledgerline.ledger.domain.Posting;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The ledger's use cases. Framework-free: Spring wires it in the service module, and the
 * browser demo runs the same class compiled to WebAssembly.
 *
 * <p>Every write follows the same shape:
 *
 * <ol>
 *   <li>Lock the idempotency key, then every touched account in ascending id order.
 *   <li>If the key was used before, return the stored result (same body) or refuse (different body).
 *   <li>Validate against the locked state: accounts open, currencies match, balance policies hold.
 *   <li>Append the entry, write the outbox event and the idempotency record, all in one transaction.
 * </ol>
 */
public final class LedgerService {

    private final LedgerStore store;
    private final Clock clock;
    private final Supplier<UUID> ids;

    public LedgerService(LedgerStore store, Clock clock, Supplier<UUID> ids) {
        this.store = store;
        this.clock = clock;
        this.ids = ids;
    }

    public LedgerService(LedgerStore store, Clock clock) {
        this(store, clock, new UuidV7(clock));
    }

    public void openAccount(Account account) {
        store.inTransaction(Optional.empty(), new TreeSet<>(), tx -> {
            if (tx.account(account.id()).isPresent()) {
                throw new IllegalStateException("account " + account.id() + " already exists");
            }
            tx.createAccount(account);
            return null;
        });
    }

    public Results.Posted transfer(Transfer cmd) {
        List<Leg> legs = List.of(
                new Leg(cmd.from(), io.ledgerline.ledger.domain.Side.DEBIT, cmd.amount()),
                new Leg(cmd.to(), io.ledgerline.ledger.domain.Side.CREDIT, cmd.amount()));
        return postLegs(cmd, legs, cmd.description());
    }

    public Results.Posted post(PostEntry cmd) {
        return postLegs(cmd, cmd.legs(), cmd.description());
    }

    public Results.HoldPlaced placeHold(PlaceHold cmd) {
        return idempotent(cmd, lockSet(cmd.account()), id -> new Results.HoldPlaced(new HoldId(UUID.fromString(id)), true), tx -> {
            Instant now = clock.instant();
            Account account = requireOpen(tx, cmd.account());
            requireCurrency(account, cmd.amount());
            long available = available(tx, account, now);
            if (!account.policy().permits(Math.subtractExact(available, cmd.amount().minor()))) {
                throw new LedgerException.InsufficientFunds(account.id(), available, cmd.amount().minor());
            }
            Hold hold = new Hold(new HoldId(ids.get()), account.id(), cmd.amount(), now, now.plus(cmd.ttl()), Hold.Status.PENDING);
            tx.saveHold(hold);
            tx.emit(new LedgerEvent.HoldPlaced(hold.id(), hold.account(), hold.amount(), hold.expiresAt(), now));
            return new Outcome<>(new Results.HoldPlaced(hold.id(), false), hold.id().toString());
        });
    }

    /**
     * Captures a pending hold: posts an entry from the held account to {@code destination} and
     * marks the hold captured, atomically. A partial capture releases the remainder.
     */
    public Results.Posted captureHold(CaptureHold cmd) {
        Hold planned = store.findHold(cmd.holdId()).orElseThrow(() -> new LedgerException.HoldNotFound(cmd.holdId()));
        return idempotent(cmd, lockSet(planned.account(), cmd.destination()), Results.Posted::replayedFrom, tx -> {
            Instant now = clock.instant();
            Hold hold = tx.hold(cmd.holdId()).orElseThrow(() -> new LedgerException.HoldNotFound(cmd.holdId()));
            if (hold.status() != Hold.Status.PENDING) {
                throw new LedgerException.HoldNotPending(hold.id(), hold.status());
            }
            if (!now.isBefore(hold.expiresAt())) {
                throw new LedgerException.HoldExpired(hold.id());
            }
            Money amount = cmd.amount().orElse(hold.amount());
            if (amount.compareTo(hold.amount()) > 0) {
                throw new LedgerException.CaptureExceedsHold(hold.id(), hold.amount(), amount);
            }
            // Release the hold first so the capture is checked against funds the hold was protecting.
            Hold captured = hold.withStatus(Hold.Status.CAPTURED);
            tx.saveHold(captured);
            EntryId entryId = applyLegs(tx, List.of(
                    new Leg(hold.account(), io.ledgerline.ledger.domain.Side.DEBIT, amount),
                    new Leg(cmd.destination(), io.ledgerline.ledger.domain.Side.CREDIT, amount)),
                    "capture of hold " + hold.id(), now);
            tx.emit(new LedgerEvent.HoldReleased(hold.id(), Hold.Status.CAPTURED, amount, now));
            return new Outcome<>(new Results.Posted(entryId, false), entryId.toString());
        });
    }

    /** Voids a pending hold. Voiding an already-voided hold is a no-op, so retries are safe. */
    public void voidHold(HoldId holdId) {
        Hold planned = store.findHold(holdId).orElseThrow(() -> new LedgerException.HoldNotFound(holdId));
        store.inTransaction(Optional.empty(), lockSet(planned.account()), tx -> {
            Hold hold = tx.hold(holdId).orElseThrow(() -> new LedgerException.HoldNotFound(holdId));
            switch (hold.status()) {
                case VOIDED -> { }
                case CAPTURED -> throw new LedgerException.HoldNotPending(holdId, hold.status());
                case PENDING -> {
                    Instant now = clock.instant();
                    tx.saveHold(hold.withStatus(Hold.Status.VOIDED));
                    tx.emit(new LedgerEvent.HoldReleased(holdId, Hold.Status.VOIDED, Money.zero(hold.amount().currency()), now));
                }
            }
            return null;
        });
    }

    public Results.Balance balance(AccountId id) {
        return store.inTransaction(Optional.empty(), lockSet(id), tx -> {
            Account account = tx.account(id).orElseThrow(() -> new LedgerException.AccountNotFound(id));
            Instant now = clock.instant();
            long posted = tx.postedBalance(id);
            long held = tx.activeHoldTotal(id, now);
            return new Results.Balance(id,
                    Money.ofMinor(posted, account.currency()),
                    Money.ofMinor(held, account.currency()),
                    Money.ofMinor(Math.subtractExact(posted, held), account.currency()));
        });
    }

    // ---------------------------------------------------------------------------------------

    private Results.Posted postLegs(Command cmd, List<Leg> legs, String description) {
        AccountId[] accounts = legs.stream().map(Leg::account).toArray(AccountId[]::new);
        return idempotent(cmd, lockSet(accounts), Results.Posted::replayedFrom, tx -> {
            EntryId id = applyLegs(tx, legs, description, clock.instant());
            return new Outcome<>(new Results.Posted(id, false), id.toString());
        });
    }

    /** Validates legs against locked account state and appends the entry. Caller holds the locks. */
    private EntryId applyLegs(LedgerTx tx, List<Leg> legs, String description, Instant now) {
        List<Posting> postings = legs.stream().map(l -> new Posting(l.account(), l.side(), l.amount())).toList();
        JournalEntry entry = new JournalEntry(new EntryId(ids.get()), postings, now, description);

        // Net effect per account on its normal side; an account may appear in several legs.
        Map<AccountId, Long> delta = new LinkedHashMap<>();
        Map<AccountId, Account> accounts = new LinkedHashMap<>();
        for (Posting p : postings) {
            Account account = accounts.computeIfAbsent(p.account(), a -> requireOpen(tx, a));
            requireCurrency(account, p.amount());
            delta.merge(account.id(), account.kind().signedDelta(p.side(), p.amount().minor()), Math::addExact);
        }
        for (Map.Entry<AccountId, Long> d : delta.entrySet()) {
            if (d.getValue() >= 0) {
                continue; // an account that only gains money can always accept it
            }
            Account account = accounts.get(d.getKey());
            long available = available(tx, account, now);
            if (!account.policy().permits(Math.addExact(available, d.getValue()))) {
                throw new LedgerException.InsufficientFunds(account.id(), available, -d.getValue());
            }
        }
        tx.append(entry);
        tx.emit(new LedgerEvent.EntryPosted(entry.id(), entry.postings(), description, now));
        return entry.id();
    }

    private <R> R idempotent(Command cmd, SortedSet<AccountId> locks, Function<String, R> replay, Function<LedgerTx, Outcome<R>> work) {
        String fingerprint = Fingerprint.of(cmd);
        return store.inTransaction(Optional.of(cmd.idempotencyKey()), locks, tx -> {
            Optional<IdempotencyRecord> previous = tx.idempotency(cmd.idempotencyKey());
            if (previous.isPresent()) {
                if (!previous.get().fingerprint().equals(fingerprint)) {
                    throw new LedgerException.IdempotencyConflict(cmd.idempotencyKey().toString());
                }
                return replay.apply(previous.get().resultId());
            }
            Outcome<R> outcome = work.apply(tx);
            tx.saveIdempotency(new IdempotencyRecord(cmd.idempotencyKey(), fingerprint, outcome.resultId(), clock.instant()));
            return outcome.result();
        });
    }

    private record Outcome<R>(R result, String resultId) {}

    private static long available(LedgerTx tx, Account account, Instant now) {
        return Math.subtractExact(tx.postedBalance(account.id()), tx.activeHoldTotal(account.id(), now));
    }

    private static Account requireOpen(LedgerTx tx, AccountId id) {
        Account account = tx.account(id).orElseThrow(() -> new LedgerException.AccountNotFound(id));
        if (!account.canPost()) {
            throw new LedgerException.AccountNotOpen(id, account.status());
        }
        return account;
    }

    private static void requireCurrency(Account account, Money amount) {
        if (account.currency() != amount.currency()) {
            throw new LedgerException.CurrencyMismatch(account.currency(), amount.currency());
        }
    }

    private static SortedSet<AccountId> lockSet(AccountId... ids) {
        return new TreeSet<>(List.of(ids));
    }
}
