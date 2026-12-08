package io.ledgerline.ledger.adapter.memory;

import io.ledgerline.ledger.application.port.IdempotencyKey;
import io.ledgerline.ledger.application.port.IdempotencyRecord;
import io.ledgerline.ledger.application.port.LedgerStore;
import io.ledgerline.ledger.application.port.LedgerTx;
import io.ledgerline.ledger.domain.Account;
import io.ledgerline.ledger.domain.Hold;
import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.Ids.HoldId;
import io.ledgerline.ledger.domain.JournalEntry;
import io.ledgerline.ledger.domain.LedgerEvent;
import io.ledgerline.ledger.domain.Posting;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

/**
 * Reference implementation of {@link LedgerStore} that keeps everything in memory.
 *
 * <p>It has the same concurrency contract as the Postgres adapter: one lock per account, taken in
 * ascending id order after a striped lock on the idempotency key. Writes go to a per-transaction
 * buffer and are applied only at commit, so an exception anywhere in the transaction, including
 * an injected crash, leaves no trace. The property tests and the browser demo run against this
 * class; the Postgres adapter runs the same contract tests.
 */
public final class InMemoryLedgerStore implements LedgerStore {

    /** Called just before a transaction commits; throwing simulates a crash at that point. */
    @FunctionalInterface
    public interface CommitHook {
        void beforeCommit();
    }

    private static final int KEY_STRIPES = 1024;

    private final Map<AccountId, Account> accounts = new ConcurrentHashMap<>();
    private final Map<AccountId, ReentrantLock> accountLocks = new ConcurrentHashMap<>();
    private final Map<AccountId, Long> posted = new ConcurrentHashMap<>();
    private final Map<HoldId, Hold> holds = new ConcurrentHashMap<>();
    private final Map<IdempotencyKey, IdempotencyRecord> idempotency = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<JournalEntry> journal = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<LedgerEvent> outbox = new ConcurrentLinkedQueue<>();
    private final ReentrantLock[] keyStripes = new ReentrantLock[KEY_STRIPES];
    private final ReentrantLock accountCreation = new ReentrantLock();
    private volatile CommitHook commitHook = () -> {};

    public InMemoryLedgerStore() {
        for (int i = 0; i < KEY_STRIPES; i++) {
            keyStripes[i] = new ReentrantLock();
        }
    }

    public void setCommitHook(CommitHook hook) {
        this.commitHook = hook == null ? () -> {} : hook;
    }

    @Override
    public <T> T inTransaction(Optional<IdempotencyKey> key, SortedSet<AccountId> lockOrder, Function<LedgerTx, T> work) {
        List<ReentrantLock> held = new ArrayList<>(lockOrder.size() + 1);
        try {
            key.ifPresent(k -> lock(held, keyStripes[Math.floorMod(k.hashCode(), KEY_STRIPES)]));
            for (AccountId id : lockOrder) {
                lock(held, accountLocks.computeIfAbsent(id, a -> new ReentrantLock()));
            }
            Tx tx = new Tx(lockOrder);
            T result = work.apply(tx);
            commitHook.beforeCommit();
            tx.commit();
            return result;
        } finally {
            for (int i = held.size() - 1; i >= 0; i--) {
                held.get(i).unlock();
            }
        }
    }

    private static void lock(List<ReentrantLock> held, ReentrantLock lock) {
        lock.lock();
        held.add(lock);
    }

    @Override
    public Optional<Hold> findHold(HoldId id) {
        return Optional.ofNullable(holds.get(id));
    }

    /** Snapshot of the journal in commit order. */
    public List<JournalEntry> journal() {
        return List.copyOf(journal);
    }

    /** Snapshot of the outbox in commit order. */
    public List<LedgerEvent> outbox() {
        return List.copyOf(outbox);
    }

    public List<Account> accounts() {
        return List.copyOf(accounts.values());
    }

    /** Cached balance; the audit recomputes it from the journal to prove the two agree. */
    public long cachedBalance(AccountId id) {
        return posted.getOrDefault(id, 0L);
    }

    private final class Tx implements LedgerTx {
        private final SortedSet<AccountId> locked;
        private final Map<AccountId, Account> newAccounts = new HashMap<>();
        private final Map<AccountId, Long> balanceDelta = new HashMap<>();
        private final Map<HoldId, Hold> holdWrites = new HashMap<>();
        private final List<JournalEntry> entries = new ArrayList<>();
        private final List<LedgerEvent> events = new ArrayList<>();
        private final Map<IdempotencyKey, IdempotencyRecord> keys = new HashMap<>();

        Tx(SortedSet<AccountId> locked) {
            this.locked = locked;
        }

        @Override
        public Optional<Account> account(AccountId id) {
            Account pending = newAccounts.get(id);
            return pending != null ? Optional.of(pending) : Optional.ofNullable(accounts.get(id));
        }

        @Override
        public void createAccount(Account account) {
            newAccounts.put(account.id(), account);
        }

        @Override
        public long postedBalance(AccountId id) {
            requireLocked(id);
            return Math.addExact(posted.getOrDefault(id, 0L), balanceDelta.getOrDefault(id, 0L));
        }

        @Override
        public long activeHoldTotal(AccountId id, Instant now) {
            requireLocked(id);
            Map<HoldId, Hold> view = new HashMap<>();
            holds.values().stream().filter(h -> h.account().equals(id)).forEach(h -> view.put(h.id(), h));
            holdWrites.values().stream().filter(h -> h.account().equals(id)).forEach(h -> view.put(h.id(), h));
            return view.values().stream().filter(h -> h.isActiveAt(now)).mapToLong(h -> h.amount().minor()).reduce(0L, Math::addExact);
        }

        @Override
        public Optional<Hold> hold(HoldId id) {
            Hold pending = holdWrites.get(id);
            return pending != null ? Optional.of(pending) : Optional.ofNullable(holds.get(id));
        }

        @Override
        public void saveHold(Hold hold) {
            requireLocked(hold.account());
            holdWrites.put(hold.id(), hold);
        }

        @Override
        public void append(JournalEntry entry) {
            for (Posting p : entry.postings()) {
                requireLocked(p.account());
                Account account = account(p.account()).orElseThrow();
                balanceDelta.merge(p.account(), account.kind().signedDelta(p.side(), p.amount().minor()), Math::addExact);
            }
            entries.add(entry);
        }

        @Override
        public void emit(LedgerEvent event) {
            events.add(event);
        }

        @Override
        public Optional<IdempotencyRecord> idempotency(IdempotencyKey key) {
            IdempotencyRecord pending = keys.get(key);
            return pending != null ? Optional.of(pending) : Optional.ofNullable(idempotency.get(key));
        }

        @Override
        public void saveIdempotency(IdempotencyRecord record) {
            keys.put(record.key(), record);
        }

        void commit() {
            accountCreation.lock();
            try {
                for (Account a : newAccounts.values()) {
                    if (accounts.putIfAbsent(a.id(), a) != null) {
                        throw new io.ledgerline.ledger.domain.LedgerException.AccountAlreadyExists(a.id());
                    }
                }
            } finally {
                accountCreation.unlock();
            }
            balanceDelta.forEach((id, d) -> posted.merge(id, d, Math::addExact));
            holds.putAll(holdWrites);
            idempotency.putAll(keys);
            journal.addAll(entries);
            outbox.addAll(events);
        }

        private void requireLocked(AccountId id) {
            if (!locked.contains(id)) {
                throw new IllegalStateException("account " + id + " was not locked by this transaction");
            }
        }
    }
}
