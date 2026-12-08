package io.ledgerline.payments.saga;

import io.ledgerline.ledger.domain.Currency;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.UUID;
import java.util.function.Supplier;

/** Entry point for submitting payments: idempotent on (client, key), then drives the saga. */
public final class Payments {

    public record Submit(String client, String idempotencyKey, UUID payer, UUID payee, long sourceMinor,
                         Currency sourceCurrency, Currency targetCurrency) {

        String fingerprint() {
            String canonical = "%s|%s|%d|%s|%s".formatted(payer, payee, sourceMinor, sourceCurrency, targetCurrency);
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** The stored payment, and whether this call was a retry of an earlier submission. */
    public record Submitted(Payment payment, boolean replayed) {}

    /** A key was reused with a different request body. */
    public static final class IdempotencyConflict extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public IdempotencyConflict(String key) {
            super("idempotency key " + key + " was already used with a different request body");
        }
    }

    private final Ports.Store store;
    private final SagaEngine engine;
    private final Clock clock;
    private final Supplier<UUID> ids;

    public Payments(Ports.Store store, SagaEngine engine, Clock clock, Supplier<UUID> ids) {
        this.store = store;
        this.engine = engine;
        this.clock = clock;
        this.ids = ids;
    }

    /**
     * Records the payment (or finds the one already recorded under this key) and drives it as
     * far as it can go synchronously. Anything left over is finished by the background worker.
     */
    public Submitted submit(Submit cmd) {
        String fingerprint = cmd.fingerprint();
        Payment candidate = Payment.create(ids.get(), cmd.client(), cmd.idempotencyKey(), fingerprint, cmd.payer(), cmd.payee(),
                cmd.sourceMinor(), cmd.sourceCurrency(), cmd.targetCurrency(), clock.instant());
        Payment stored = store.insertIfAbsent(candidate);
        if (!stored.fingerprint().equals(fingerprint)) {
            throw new IdempotencyConflict(cmd.idempotencyKey());
        }
        boolean replayed = !stored.id().equals(candidate.id());
        return new Submitted(stored.state().terminal() ? stored : engine.drive(stored.id()), replayed);
    }
}
