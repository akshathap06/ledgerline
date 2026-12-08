package io.ledgerline.payments.saga;

import io.ledgerline.ledger.domain.Currency;
import io.ledgerline.payments.saga.Payment.State;
import io.ledgerline.payments.saga.Ports.Leg;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The payment saga's state machine: one method that runs the step for the payment's current
 * state, and one that decides where to go when a step fails for good.
 *
 * <p>The saga is crash-safe because every ledger write uses an idempotency key derived from
 * {@code payment id + step name}. If the process dies after the ledger committed a step but
 * before the saga recorded it, the step runs again, the ledger recognises the key and returns the
 * original result, and the saga moves on. Money moves exactly once even though the call may be
 * made many times.
 *
 * <pre>
 *  PENDING ──hold──▶ HELD ──quote──▶ QUOTED ──capture──▶ CAPTURED ──settle──▶ COMPLETED
 *     │                │  ▲             │                     │      (same currency: QUOTED ──▶ COMPLETED)
 *     │                │  └─requote─────┤                     │
 *     ▼                ▼                ▼                     ▼
 *   FAILED ◀──void── VOIDING ◀──────────┘     FAILED ◀──refund── REVERSING
 * </pre>
 */
public final class PaymentSaga {

    public record Transition(Payment next, String detail) {}

    static final Duration HOLD_TTL = Duration.ofMinutes(10);
    static final int MAX_REQUOTES = 3;

    private final Ports.Ledger ledger;
    private final Ports.Fx fx;

    public PaymentSaga(Ports.Ledger ledger, Ports.Fx fx) {
        this.ledger = ledger;
        this.fx = fx;
    }

    /**
     * Runs one step.
     *
     * @throws StepFailure.Transient to retry later
     * @throws StepFailure.Permanent to compensate via {@link #compensate}
     */
    public Transition step(Payment p, Instant now) {
        return switch (p.state()) {
            case PENDING -> {
                UUID hold = ledger.placeHold(key(p, "hold"), p.payer(), p.sourceMinor(), p.sourceCurrency(), HOLD_TTL);
                yield new Transition(p.withHold(hold).to(State.HELD, now), "reserved funds with hold " + hold);
            }
            case HELD -> {
                if (!p.crossCurrency()) {
                    yield new Transition(p.withQuote(null, p.sourceMinor()).to(State.QUOTED, now), "same currency; no FX needed");
                }
                Ports.Quote quote = fx.createQuote(p.sourceCurrency(), p.targetCurrency(), p.sourceMinor());
                yield new Transition(p.withQuote(quote.id(), quote.targetMinor()).to(State.QUOTED, now),
                        "quote %s: %d %s -> %d %s".formatted(quote.id(), p.sourceMinor(), p.sourceCurrency(), quote.targetMinor(), p.targetCurrency()));
            }
            case QUOTED -> {
                if (!p.crossCurrency()) {
                    ledger.captureHold(key(p, "capture"), p.holdId(), p.payee(), p.sourceMinor(), p.sourceCurrency());
                    yield new Transition(p.to(State.COMPLETED, now), "captured hold directly to payee");
                }
                try {
                    fx.getQuote(p.quoteId());
                } catch (StepFailure.QuoteExpired expired) {
                    if (p.requotes() >= MAX_REQUOTES) {
                        throw new StepFailure.Permanent("quote_expired", "quote expired " + (p.requotes() + 1) + " times");
                    }
                    yield new Transition(p.requoted().to(State.HELD, now), "quote expired before capture; requoting");
                }
                ledger.captureHold(key(p, "capture"), p.holdId(), ledger.clearingAccount(p.sourceCurrency()), p.sourceMinor(), p.sourceCurrency());
                yield new Transition(p.to(State.CAPTURED, now), "captured into " + p.sourceCurrency() + " clearing");
            }
            case CAPTURED -> {
                Currency target = p.targetCurrency();
                ledger.post(key(p, "settle"), List.of(
                        new Leg(ledger.clearingAccount(target), true, p.targetMinor(), target),
                        new Leg(p.payee(), false, p.targetMinor(), target)), "settlement of payment " + p.id());
                yield new Transition(p.to(State.COMPLETED, now), "paid " + p.targetMinor() + " " + target + " to payee");
            }
            case VOIDING -> {
                try {
                    ledger.voidHold(p.holdId());
                } catch (StepFailure.Permanent alreadyCaptured) {
                    // A capture committed but the saga crashed before recording it. Cross-currency
                    // captures sit in clearing and can be refunded; anything else needs a human.
                    if ("hold_not_pending".equals(alreadyCaptured.code()) && p.crossCurrency()) {
                        yield new Transition(p.to(State.REVERSING, now), "hold was already captured; refunding instead");
                    }
                    throw alreadyCaptured;
                }
                yield new Transition(p.to(State.FAILED, now), "released hold; payer was never charged");
            }
            case REVERSING -> {
                Currency source = p.sourceCurrency();
                ledger.post(key(p, "reverse"), List.of(
                        new Leg(ledger.clearingAccount(source), true, p.sourceMinor(), source),
                        new Leg(p.payer(), false, p.sourceMinor(), source)), "refund of payment " + p.id());
                yield new Transition(p.to(State.FAILED, now), "refunded " + p.sourceMinor() + " " + source + " to payer");
            }
            case COMPLETED, FAILED, MANUAL_REVIEW -> throw new IllegalStateException("payment " + p.id() + " is already " + p.state());
        };
    }

    /** Where a payment goes when the step for its current state fails permanently. */
    public Payment compensate(Payment p, StepFailure.Permanent failure, Instant now) {
        return switch (p.state()) {
            case PENDING -> p.failedWith(failure.code()).to(State.FAILED, now);
            case HELD, QUOTED -> p.failedWith(failure.code()).to(State.VOIDING, now);
            case CAPTURED -> p.failedWith(failure.code()).to(State.REVERSING, now);
            case VOIDING, REVERSING -> p.failedWith(describe(p.failure()) + "; compensation failed: " + failure.code())
                    .to(State.MANUAL_REVIEW, now);
            case COMPLETED, FAILED, MANUAL_REVIEW -> throw new IllegalStateException("payment " + p.id() + " is already " + p.state());
        };
    }

    /** Ledger idempotency key for one step of one payment. Stable across retries and restarts. */
    static String key(Payment p, String step) {
        return "payment:" + p.id() + ":" + step;
    }

    private static String describe(String failure) {
        return failure == null ? "unknown" : failure;
    }
}
