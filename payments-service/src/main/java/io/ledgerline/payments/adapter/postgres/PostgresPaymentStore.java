package io.ledgerline.payments.adapter.postgres;

import io.ledgerline.ledger.domain.Currency;
import io.ledgerline.payments.saga.Payment;
import io.ledgerline.payments.saga.Ports;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Saga persistence on Postgres.
 *
 * <ul>
 *   <li><b>Leases</b> ({@code lease_owner}, {@code lease_until}) make sure one worker drives a
 *       payment at a time, and expire on their own if that worker dies.
 *   <li><b>Optimistic versions</b>: a transition is written with {@code where version = ?}, so a
 *       worker that lost its lease mid-step cannot overwrite the state a newer worker wrote.
 *   <li>Each transition is appended to {@code payment_transitions} in the same transaction.
 * </ul>
 */
public final class PostgresPaymentStore implements Ports.Store {

    private static final String TERMINAL = "('COMPLETED', 'FAILED', 'MANUAL_REVIEW')";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    public PostgresPaymentStore(JdbcClient jdbc, PlatformTransactionManager txManager) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
    }

    @Override
    public Payment insertIfAbsent(Payment p) {
        jdbc.sql("""
                insert into payments (id, client, idempotency_key, fingerprint, payer, payee, source_minor, source_currency,
                                      target_currency, state, next_attempt_at, created_at, updated_at)
                values (:id, :client, :key, :fingerprint, :payer, :payee, :minor, :source, :target, :state, :next, :created, :updated)
                on conflict (client, idempotency_key) do nothing
                """)
                .param("id", p.id())
                .param("client", p.client())
                .param("key", p.idempotencyKey())
                .param("fingerprint", p.fingerprint())
                .param("payer", p.payer())
                .param("payee", p.payee())
                .param("minor", p.sourceMinor())
                .param("source", p.sourceCurrency().name())
                .param("target", p.targetCurrency().name())
                .param("state", p.state().name())
                .param("next", utc(p.nextAttemptAt()))
                .param("created", utc(p.createdAt()))
                .param("updated", utc(p.updatedAt()))
                .update();
        return jdbc.sql("select * from payments where client = :client and idempotency_key = :key")
                .param("client", p.client())
                .param("key", p.idempotencyKey())
                .query(PostgresPaymentStore::payment)
                .single();
    }

    @Override
    public Optional<Payment> find(UUID id) {
        return jdbc.sql("select * from payments where id = :id").param("id", id).query(PostgresPaymentStore::payment).optional();
    }

    @Override
    public Optional<Payment> save(Payment next, Payment.State from, String detail) {
        return tx.execute(status -> {
            int updated = jdbc.sql("""
                    update payments
                       set state = :state, hold_id = :hold, quote_id = :quote, target_minor = :target, requotes = :requotes,
                           attempts = :attempts, next_attempt_at = :next, failure = :failure, updated_at = :updated,
                           version = version + 1
                     where id = :id and version = :version
                    """)
                    .param("state", next.state().name())
                    .param("hold", next.holdId())
                    .param("quote", next.quoteId())
                    .param("target", next.targetMinor())
                    .param("requotes", next.requotes())
                    .param("attempts", next.attempts())
                    .param("next", utc(next.nextAttemptAt()))
                    .param("failure", next.failure())
                    .param("updated", utc(next.updatedAt()))
                    .param("id", next.id())
                    .param("version", next.version())
                    .update();
            if (updated == 0) {
                return Optional.<Payment>empty();
            }
            jdbc.sql("insert into payment_transitions (payment_id, from_state, to_state, detail) values (:id, :from, :to, :detail)")
                    .param("id", next.id())
                    .param("from", from.name())
                    .param("to", next.state().name())
                    .param("detail", detail)
                    .update();
            return Optional.of(next.bumpVersion());
        });
    }

    @Override
    public Optional<Payment> lease(UUID id, String owner, Instant now, Duration length) {
        return jdbc.sql("""
                update payments
                   set lease_owner = :owner, lease_until = :until
                 where id = :id
                   and (lease_until is null or lease_until < :now or lease_owner = :owner)
                returning *
                """)
                .param("owner", owner)
                .param("until", utc(now.plus(length)))
                .param("id", id)
                .param("now", utc(now))
                .query(PostgresPaymentStore::payment)
                .optional();
    }

    @Override
    public void release(UUID id, String owner) {
        jdbc.sql("update payments set lease_owner = null, lease_until = null where id = :id and lease_owner = :owner")
                .param("id", id)
                .param("owner", owner)
                .update();
    }

    @Override
    public List<UUID> due(Instant now, int limit) {
        return jdbc.sql("select id from payments where state not in " + TERMINAL + """
                 and next_attempt_at <= :now
                 and (lease_until is null or lease_until < :now)
                 order by next_attempt_at
                 limit :limit
                """)
                .param("now", utc(now))
                .param("limit", limit)
                .query(UUID.class)
                .list();
    }

    private static Payment payment(ResultSet rs, int row) throws SQLException {
        return new Payment(
                rs.getObject("id", UUID.class),
                rs.getString("client"),
                rs.getString("idempotency_key"),
                rs.getString("fingerprint"),
                rs.getObject("payer", UUID.class),
                rs.getObject("payee", UUID.class),
                rs.getLong("source_minor"),
                Currency.valueOf(rs.getString("source_currency").trim()),
                Currency.valueOf(rs.getString("target_currency").trim()),
                Payment.State.valueOf(rs.getString("state")),
                rs.getObject("hold_id", UUID.class),
                rs.getString("quote_id"),
                rs.getObject("target_minor", Long.class),
                rs.getInt("requotes"),
                rs.getInt("attempts"),
                instant(rs, "next_attempt_at"),
                rs.getString("failure"),
                rs.getLong("version"),
                instant(rs, "created_at"),
                instant(rs, "updated_at"));
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class).toInstant();
    }
}
