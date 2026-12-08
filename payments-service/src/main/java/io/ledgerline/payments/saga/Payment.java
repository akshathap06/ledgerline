package io.ledgerline.payments.saga;

import io.ledgerline.ledger.domain.Currency;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One cross-account (and possibly cross-currency) payment and where its saga stands.
 *
 * <p>Fields that only exist after a step has run ({@code holdId}, {@code quoteId},
 * {@code targetMinor}, {@code failure}) are null until then. {@code version} is the optimistic
 * lock: a saga step is persisted only if nobody else advanced the payment in the meantime.
 */
public record Payment(
        UUID id,
        String client,
        String idempotencyKey,
        String fingerprint,
        UUID payer,
        UUID payee,
        long sourceMinor,
        Currency sourceCurrency,
        Currency targetCurrency,
        State state,
        UUID holdId,
        String quoteId,
        Long targetMinor,
        int requotes,
        int attempts,
        Instant nextAttemptAt,
        String failure,
        long version,
        Instant createdAt,
        Instant updatedAt) {

    /**
     * Saga states. Forward path: PENDING → HELD → QUOTED → (CAPTURED →) COMPLETED. Compensation:
     * VOIDING releases an uncaptured hold, REVERSING refunds money that was already captured.
     * MANUAL_REVIEW means a compensation itself failed permanently and a human must look.
     */
    public enum State {
        PENDING,
        HELD,
        QUOTED,
        CAPTURED,
        COMPLETED,
        VOIDING,
        REVERSING,
        FAILED,
        MANUAL_REVIEW;

        public boolean terminal() {
            return this == COMPLETED || this == FAILED || this == MANUAL_REVIEW;
        }
    }

    public Payment {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(sourceCurrency, "sourceCurrency");
        Objects.requireNonNull(targetCurrency, "targetCurrency");
    }

    public static Payment create(UUID id, String client, String key, String fingerprint, UUID payer, UUID payee,
                                 long sourceMinor, Currency source, Currency target, Instant now) {
        if (sourceMinor <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
        if (payer.equals(payee)) {
            throw new IllegalArgumentException("payer and payee must differ");
        }
        return new Payment(id, client, key, fingerprint, payer, payee, sourceMinor, source, target, State.PENDING,
                null, null, null, 0, 0, now, null, 0, now, now);
    }

    public boolean crossCurrency() {
        return sourceCurrency != targetCurrency;
    }

    Payment to(State next, Instant now) {
        return new Payment(id, client, idempotencyKey, fingerprint, payer, payee, sourceMinor, sourceCurrency, targetCurrency,
                next, holdId, quoteId, targetMinor, requotes, 0, now, failure, version, createdAt, now);
    }

    Payment withHold(UUID hold) {
        return new Payment(id, client, idempotencyKey, fingerprint, payer, payee, sourceMinor, sourceCurrency, targetCurrency,
                state, hold, quoteId, targetMinor, requotes, attempts, nextAttemptAt, failure, version, createdAt, updatedAt);
    }

    Payment withQuote(String quote, long target) {
        return new Payment(id, client, idempotencyKey, fingerprint, payer, payee, sourceMinor, sourceCurrency, targetCurrency,
                state, holdId, quote, target, requotes, attempts, nextAttemptAt, failure, version, createdAt, updatedAt);
    }

    Payment requoted() {
        return new Payment(id, client, idempotencyKey, fingerprint, payer, payee, sourceMinor, sourceCurrency, targetCurrency,
                state, holdId, null, null, requotes + 1, attempts, nextAttemptAt, failure, version, createdAt, updatedAt);
    }

    Payment failedWith(String reason) {
        return new Payment(id, client, idempotencyKey, fingerprint, payer, payee, sourceMinor, sourceCurrency, targetCurrency,
                state, holdId, quoteId, targetMinor, requotes, attempts, nextAttemptAt, reason, version, createdAt, updatedAt);
    }

    Payment retryAt(Instant when, Instant now) {
        return new Payment(id, client, idempotencyKey, fingerprint, payer, payee, sourceMinor, sourceCurrency, targetCurrency,
                state, holdId, quoteId, targetMinor, requotes, attempts + 1, when, failure, version, createdAt, now);
    }

    /** The persisted copy after a successful optimistic write. */
    public Payment bumpVersion() {
        return new Payment(id, client, idempotencyKey, fingerprint, payer, payee, sourceMinor, sourceCurrency, targetCurrency,
                state, holdId, quoteId, targetMinor, requotes, attempts, nextAttemptAt, failure, version + 1, createdAt, updatedAt);
    }
}
