package io.ledgerline.ledger.service.postgres;

import io.ledgerline.ledger.application.port.IdempotencyKey;
import io.ledgerline.ledger.application.port.IdempotencyRecord;
import io.ledgerline.ledger.application.port.LedgerStore;
import io.ledgerline.ledger.application.port.LedgerTx;
import io.ledgerline.ledger.domain.Account;
import io.ledgerline.ledger.domain.AccountKind;
import io.ledgerline.ledger.domain.BalancePolicy;
import io.ledgerline.ledger.domain.Currency;
import io.ledgerline.ledger.domain.Hold;
import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.Ids.HoldId;
import io.ledgerline.ledger.domain.JournalEntry;
import io.ledgerline.ledger.domain.LedgerEvent;
import io.ledgerline.ledger.domain.LedgerException;
import io.ledgerline.ledger.domain.Money;
import io.ledgerline.ledger.domain.Posting;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.SortedSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Postgres implementation of the ledger's persistence port.
 *
 * <p>Concurrency control is pessimistic and explicit:
 *
 * <ol>
 *   <li>{@code pg_advisory_xact_lock} on a hash of the idempotency key, so two concurrent retries
 *       of the same request queue behind each other and the second sees the first's result.
 *   <li>{@code select ... for update} on each touched account's balance row, one at a time in
 *       ascending account order, so two transfers in opposite directions cannot deadlock.
 * </ol>
 *
 * <p>Both locks are released at commit or rollback. The journal, holds, idempotency record and
 * outbox event are written in the same transaction, so either all of them exist or none do.
 */
public final class PostgresLedgerStore implements LedgerStore {

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final OutboxSerializer outbox;
    private final Supplier<UUID> eventIds;

    public PostgresLedgerStore(JdbcClient jdbc, PlatformTransactionManager txManager, OutboxSerializer outbox, Supplier<UUID> eventIds) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(txManager);
        this.outbox = outbox;
        this.eventIds = eventIds;
    }

    @Override
    public <T> T inTransaction(Optional<IdempotencyKey> key, SortedSet<AccountId> lockOrder, Function<LedgerTx, T> work) {
        return transactions.execute(status -> {
            key.ifPresent(k -> jdbc.sql("select 1 from (select pg_advisory_xact_lock(hashtextextended(:k, 0))) as l")
                    .param("k", k.toString())
                    .query(Integer.class)
                    .single());
            for (AccountId id : lockOrder) {
                // A missing row simply locks nothing; the use case then reports AccountNotFound.
                jdbc.sql("select posted from account_balances where account_id = :id for update")
                        .param("id", id.value())
                        .query(Long.class)
                        .optional();
            }
            return work.apply(new Tx(lockOrder));
        });
    }

    @Override
    public Optional<Hold> findHold(HoldId id) {
        return jdbc.sql("select * from holds where id = :id").param("id", id.value()).query(PostgresLedgerStore::hold).optional();
    }

    private final class Tx implements LedgerTx {
        private final SortedSet<AccountId> locked;

        Tx(SortedSet<AccountId> locked) {
            this.locked = locked;
        }

        @Override
        public Optional<Account> account(AccountId id) {
            return jdbc.sql("select * from accounts where id = :id").param("id", id.value()).query(PostgresLedgerStore::account).optional();
        }

        @Override
        public void createAccount(Account account) {
            long overdraft = account.policy() instanceof BalancePolicy.Overdraft o ? o.limitMinor() : 0;
            try {
                insertAccount(account, overdraft);
            } catch (DuplicateKeyException race) {
                // Two concurrent opens of the same id: the loser gets the same answer as a sequential retry.
                throw new LedgerException.AccountAlreadyExists(account.id());
            }
            jdbc.sql("insert into account_balances (account_id) values (:id)").param("id", account.id().value()).update();
        }

        private void insertAccount(Account account, long overdraft) {
            jdbc.sql("""
                    insert into accounts (id, owner_ref, currency, kind, policy, overdraft_limit, status)
                    values (:id, :owner, :currency, :kind, :policy, :overdraft, :status)
                    """)
                    .param("id", account.id().value())
                    .param("owner", account.ownerRef())
                    .param("currency", account.currency().name())
                    .param("kind", account.kind().name())
                    .param("policy", policyName(account.policy()))
                    .param("overdraft", overdraft)
                    .param("status", account.status().name())
                    .update();
        }

        @Override
        public long postedBalance(AccountId id) {
            requireLocked(id);
            return jdbc.sql("select posted from account_balances where account_id = :id")
                    .param("id", id.value()).query(Long.class).optional().orElse(0L);
        }

        @Override
        public long activeHoldTotal(AccountId id, Instant now) {
            requireLocked(id);
            return jdbc.sql("""
                    select coalesce(sum(amount), 0) from holds
                     where account_id = :id and status = 'PENDING' and expires_at > :now
                    """)
                    .param("id", id.value())
                    .param("now", utc(now))
                    .query(Long.class).single();
        }

        @Override
        public Optional<Hold> hold(HoldId id) {
            return findHold(id);
        }

        @Override
        public void saveHold(Hold hold) {
            requireLocked(hold.account());
            jdbc.sql("""
                    insert into holds (id, account_id, currency, amount, created_at, expires_at, status)
                    values (:id, :account, :currency, :amount, :created, :expires, :status)
                    on conflict (id) do update set status = excluded.status
                    """)
                    .param("id", hold.id().value())
                    .param("account", hold.account().value())
                    .param("currency", hold.amount().currency().name())
                    .param("amount", hold.amount().minor())
                    .param("created", utc(hold.createdAt()))
                    .param("expires", utc(hold.expiresAt()))
                    .param("status", hold.status().name())
                    .update();
        }

        @Override
        public void append(JournalEntry entry) {
            jdbc.sql("insert into journal_entries (id, posted_at, description) values (:id, :at, :description)")
                    .param("id", entry.id().value())
                    .param("at", utc(entry.postedAt()))
                    .param("description", entry.description())
                    .update();

            Map<AccountId, Long> delta = new HashMap<>();
            int seq = 0;
            for (Posting p : entry.postings()) {
                requireLocked(p.account());
                jdbc.sql("""
                        insert into postings (entry_id, seq, account_id, currency, side, amount)
                        values (:entry, :seq, :account, :currency, :side, :amount)
                        """)
                        .param("entry", entry.id().value())
                        .param("seq", ++seq)
                        .param("account", p.account().value())
                        .param("currency", p.amount().currency().name())
                        .param("side", p.side().name())
                        .param("amount", p.amount().minor())
                        .update();
                AccountKind kind = account(p.account()).orElseThrow().kind();
                delta.merge(p.account(), kind.signedDelta(p.side(), p.amount().minor()), Math::addExact);
            }
            delta.forEach((account, d) -> jdbc.sql("""
                    update account_balances
                       set posted = posted + :delta, version = version + 1, updated_at = now()
                     where account_id = :id
                    """)
                    .param("delta", d)
                    .param("id", account.value())
                    .update());
        }

        @Override
        public void emit(LedgerEvent event) {
            OutboxSerializer.Row row = outbox.serialize(event);
            jdbc.sql("""
                    insert into outbox (id, aggregatetype, aggregateid, type, payload)
                    values (:id, :aggregateType, :aggregateId, :type, cast(:payload as jsonb))
                    """)
                    .param("id", eventIds.get())
                    .param("aggregateType", row.aggregateType())
                    .param("aggregateId", event.aggregateId())
                    .param("type", row.type())
                    .param("payload", row.json())
                    .update();
        }

        @Override
        public Optional<IdempotencyRecord> idempotency(IdempotencyKey key) {
            return jdbc.sql("select * from idempotency_keys where client = :client and key = :key")
                    .param("client", key.client())
                    .param("key", key.key())
                    .query((rs, n) -> new IdempotencyRecord(key, rs.getString("fingerprint"), rs.getString("result_id"), instant(rs, "created_at")))
                    .optional();
        }

        @Override
        public void saveIdempotency(IdempotencyRecord record) {
            jdbc.sql("""
                    insert into idempotency_keys (client, key, fingerprint, result_id, created_at)
                    values (:client, :key, :fingerprint, :result, :created)
                    """)
                    .param("client", record.key().client())
                    .param("key", record.key().key())
                    .param("fingerprint", record.fingerprint())
                    .param("result", record.resultId())
                    .param("created", utc(record.createdAt()))
                    .update();
        }

        private void requireLocked(AccountId id) {
            if (!locked.contains(id)) {
                throw new IllegalStateException("account " + id + " was not locked by this transaction");
            }
        }
    }

    // --- row mapping ------------------------------------------------------------------------

    private static Account account(ResultSet rs, int row) throws SQLException {
        BalancePolicy policy = switch (rs.getString("policy")) {
            case "NON_NEGATIVE" -> BalancePolicy.nonNegative();
            case "OVERDRAFT" -> BalancePolicy.overdraft(rs.getLong("overdraft_limit"));
            case "UNBOUNDED" -> BalancePolicy.unbounded();
            default -> throw new IllegalStateException("unknown policy " + rs.getString("policy"));
        };
        return new Account(
                new AccountId(rs.getObject("id", UUID.class)),
                rs.getString("owner_ref"),
                Currency.valueOf(rs.getString("currency")),
                AccountKind.valueOf(rs.getString("kind")),
                policy,
                Account.Status.valueOf(rs.getString("status")));
    }

    private static Hold hold(ResultSet rs, int row) throws SQLException {
        return new Hold(
                new HoldId(rs.getObject("id", UUID.class)),
                new AccountId(rs.getObject("account_id", UUID.class)),
                Money.ofMinor(rs.getLong("amount"), Currency.valueOf(rs.getString("currency"))),
                instant(rs, "created_at"),
                instant(rs, "expires_at"),
                Hold.Status.valueOf(rs.getString("status")));
    }

    private static String policyName(BalancePolicy policy) {
        return switch (policy) {
            case BalancePolicy.NonNegative n -> "NON_NEGATIVE";
            case BalancePolicy.Overdraft o -> "OVERDRAFT";
            case BalancePolicy.Unbounded u -> "UNBOUNDED";
        };
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class).toInstant();
    }
}
