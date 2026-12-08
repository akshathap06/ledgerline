package io.ledgerline.payments.saga;

import io.ledgerline.ledger.domain.Currency;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** What the saga needs from the outside world. Adapters implement these; tests fake them. */
public final class Ports {

    private Ports() {}

    /**
     * The ledger. Every write takes an idempotency key; the saga derives keys from the payment id
     * and the step, so re-running a step after a crash replays the original ledger result
     * instead of moving money twice.
     */
    public interface Ledger {
        UUID placeHold(String idempotencyKey, UUID account, long minor, Currency currency, Duration ttl);

        void captureHold(String idempotencyKey, UUID hold, UUID destination, long minor, Currency currency);

        void post(String idempotencyKey, List<Leg> legs, String description);

        void voidHold(UUID hold);

        /** The ledger account that holds the service's FX position in one currency. */
        UUID clearingAccount(Currency currency);
    }

    public record Leg(UUID account, boolean debit, long minor, Currency currency) {}

    public interface Fx {
        Quote createQuote(Currency source, Currency target, long sourceMinor);

        /** @throws StepFailure.QuoteExpired if the quote is no longer valid. */
        Quote getQuote(String quoteId);
    }

    public record Quote(String id, long targetMinor, Instant expiresAt) {}

    /** Persistence for payments and their append-only transition log. */
    public interface Store {
        /** Inserts the payment unless (client, key) exists; returns whichever row is stored. */
        Payment insertIfAbsent(Payment payment);

        Optional<Payment> find(UUID id);

        /**
         * Saves {@code next} if the stored version is still {@code next.version()}, and appends a
         * transition record. Returns the stored copy, or empty if another worker won the race.
         */
        Optional<Payment> save(Payment next, Payment.State from, String detail);

        /** Takes a time-boxed lease so only one worker drives a payment at a time. */
        Optional<Payment> lease(UUID id, String owner, Instant now, Duration length);

        void release(UUID id, String owner);

        /** Non-terminal payments whose next attempt is due. */
        List<UUID> due(Instant now, int limit);
    }
}
