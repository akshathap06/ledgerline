package io.ledgerline.payments.saga;

/**
 * How a saga step can fail. The distinction decides what happens next:
 * {@link Transient} is retried with backoff, {@link Permanent} triggers compensation,
 * {@link QuoteExpired} triggers a fresh quote.
 */
public abstract sealed class StepFailure extends RuntimeException {

    protected StepFailure(String message, Throwable cause) {
        super(message, cause);
    }

    /** Timeouts, 5xx, connection refused: the same call may well succeed if retried. */
    public static final class Transient extends StepFailure {
        public Transient(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** The downstream service refused for a business reason (insufficient funds, frozen account). */
    public static final class Permanent extends StepFailure {
        private final String code;

        public Permanent(String code, String message) {
            super(message, null);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    public static final class QuoteExpired extends StepFailure {
        public QuoteExpired(String message) {
            super(message, null);
        }
    }
}
