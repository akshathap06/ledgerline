package io.ledgerline.payments.config;

import static org.assertj.core.api.Assertions.assertThat;

import io.ledgerline.ledger.domain.Currency;
import io.ledgerline.payments.saga.Payment;
import io.ledgerline.payments.saga.Ports;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MeteredPaymentStoreTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
    private static final String METER = "ledgerline.payments.transitions";

    /** Store stub whose {@code save} returns a canned result, so the test controls win or loss. */
    private static final class StubStore implements Ports.Store {
        Optional<Payment> saveResult = Optional.empty();

        @Override public Payment insertIfAbsent(Payment payment) { return payment; }
        @Override public Optional<Payment> find(UUID id) { return Optional.empty(); }
        @Override public Optional<Payment> save(Payment next, Payment.State from, String detail) { return saveResult; }
        @Override public Optional<Payment> lease(UUID id, String owner, Instant now, Duration length) { return Optional.empty(); }
        @Override public void release(UUID id, String owner) { }
        @Override public List<UUID> due(Instant now, int limit) { return List.of(); }
    }

    private static Payment inState(Payment.State state) {
        Payment p = Payment.create(UUID.randomUUID(), "client", "key", "fp",
                UUID.randomUUID(), UUID.randomUUID(), 100, Currency.USD, Currency.USD, T0);
        return new Payment(p.id(), p.client(), p.idempotencyKey(), p.fingerprint(), p.payer(), p.payee(),
                p.sourceMinor(), p.sourceCurrency(), p.targetCurrency(), state, null, null, null, 0, 0,
                T0, null, 1, T0, T0);
    }

    private static double count(SimpleMeterRegistry meters, String from, String to) {
        Counter c = meters.find(METER).tag("from", from).tag("to", to).counter();
        return c == null ? 0 : c.count();
    }

    @Test
    void successfulSaveCountsTransitionUsingStoredState() {
        StubStore stub = new StubStore();
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        MeteredPaymentStore store = new MeteredPaymentStore(stub, meters);
        stub.saveResult = Optional.of(inState(Payment.State.HELD));

        store.save(inState(Payment.State.HELD), Payment.State.PENDING, "held");
        store.save(inState(Payment.State.HELD), Payment.State.PENDING, "held");

        assertThat(count(meters, "PENDING", "HELD")).isEqualTo(2.0);
    }

    @Test
    void retryInSameStateIsCountedAsSelfTransition() {
        StubStore stub = new StubStore();
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        MeteredPaymentStore store = new MeteredPaymentStore(stub, meters);
        stub.saveResult = Optional.of(inState(Payment.State.QUOTED));

        store.save(inState(Payment.State.QUOTED), Payment.State.QUOTED, "retry");

        assertThat(count(meters, "QUOTED", "QUOTED")).isEqualTo(1.0);
    }

    @Test
    void lostOptimisticRaceRegistersNoCounter() {
        StubStore stub = new StubStore();
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        MeteredPaymentStore store = new MeteredPaymentStore(stub, meters);

        Optional<Payment> result = store.save(inState(Payment.State.HELD), Payment.State.PENDING, "held");

        assertThat(result).isEmpty();
        assertThat(meters.find(METER).counters()).isEmpty();
    }
}
