package io.ledgerline.payments.saga;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.DoubleSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Drives payments through {@link PaymentSaga}, persisting every transition.
 *
 * <p>Any number of engine instances can run at once: a payment is driven only by the instance
 * holding its lease, and each transition is written with an optimistic version check, so a
 * worker whose lease expired mid-step cannot overwrite a newer state. Transient failures are
 * retried with exponential backoff and full jitter; after {@code maxAttempts} they are treated as
 * permanent and the saga compensates.
 */
public final class SagaEngine {

    private static final Logger LOG = Logger.getLogger(SagaEngine.class.getName());
    private static final Duration LEASE = Duration.ofSeconds(30);

    private final Ports.Store store;
    private final PaymentSaga saga;
    private final Clock clock;
    private final String workerId;
    private final int maxAttempts;
    private final Duration baseDelay;
    private final Duration maxDelay;
    private final DoubleSupplier jitter;

    public SagaEngine(Ports.Store store, PaymentSaga saga, Clock clock, String workerId,
                      int maxAttempts, Duration baseDelay, Duration maxDelay, DoubleSupplier jitter) {
        this.store = store;
        this.saga = saga;
        this.clock = clock;
        this.workerId = workerId;
        this.maxAttempts = maxAttempts;
        this.baseDelay = baseDelay;
        this.maxDelay = maxDelay;
        this.jitter = jitter;
    }

    /**
     * Advances the payment as far as it can go right now: to a terminal state, to a scheduled
     * retry, or until another worker owns it. Returns the latest stored state.
     */
    public Payment drive(UUID id) {
        Optional<Payment> leased = store.lease(id, workerId, clock.instant(), LEASE);
        if (leased.isEmpty()) {
            return store.find(id).orElseThrow(() -> new IllegalArgumentException("no payment " + id));
        }
        Payment p = leased.get();
        try {
            while (!p.state().terminal() && !p.nextAttemptAt().isAfter(clock.instant())) {
                Instant now = clock.instant();
                Payment next;
                String detail;
                try {
                    PaymentSaga.Transition t = saga.step(p, now);
                    next = t.next();
                    detail = t.detail();
                } catch (StepFailure.Permanent e) {
                    next = saga.compensate(p, e, now);
                    detail = "permanent failure (" + e.code() + "): " + e.getMessage();
                } catch (StepFailure.Transient | StepFailure.QuoteExpired e) {
                    if (p.attempts() + 1 >= maxAttempts) {
                        next = saga.compensate(p, new StepFailure.Permanent("retries_exhausted", e.getMessage()), now);
                        detail = "gave up after " + maxAttempts + " attempts: " + e.getMessage();
                    } else {
                        next = p.retryAt(now.plus(backoff(p.attempts())), now);
                        detail = "transient failure, retry " + (p.attempts() + 1) + ": " + e.getMessage();
                    }
                } catch (RuntimeException unexpected) {
                    // Unknown errors are retried like transient ones: every step is idempotent, so
                    // retrying is always safe, and giving up early could strand a hold.
                    LOG.log(Level.WARNING, "unexpected error driving payment " + p.id(), unexpected);
                    next = p.retryAt(now.plus(backoff(p.attempts())), now);
                    detail = "unexpected error, will retry: " + unexpected;
                }
                Optional<Payment> saved = store.save(next, p.state(), detail);
                if (saved.isEmpty()) {
                    break; // our lease lapsed and another worker moved the payment on
                }
                p = saved.get();
            }
        } finally {
            store.release(id, workerId);
        }
        return p;
    }

    /** Exponential backoff with full jitter: uniform in [0, min(max, base * 2^attempt)]. */
    Duration backoff(int attempt) {
        long cap = Math.min(maxDelay.toMillis(), baseDelay.toMillis() << Math.min(attempt, 20));
        return Duration.ofMillis(Math.max(1, (long) (jitter.getAsDouble() * cap)));
    }
}
