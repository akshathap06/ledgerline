package io.ledgerline.payments.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.ledgerline.payments.saga.Payment;
import io.ledgerline.payments.saga.PaymentSaga;
import io.ledgerline.payments.saga.Ports;
import io.ledgerline.payments.saga.SagaEngine;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SagaWorkerTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    /**
     * Store stub that hands out a fixed batch of due ids and refuses every lease. With no lease and
     * no stored row, {@link SagaEngine#drive} throws, which is exactly the failure the worker must
     * survive.
     */
    private static final class StubStore implements Ports.Store {
        final List<UUID> dueIds;
        final List<UUID> leaseAttempts = new ArrayList<>();
        Instant dueAskedAt;
        int dueLimit;

        StubStore(List<UUID> dueIds) { this.dueIds = dueIds; }

        @Override public Payment insertIfAbsent(Payment payment) { return payment; }
        @Override public Optional<Payment> find(UUID id) { return Optional.empty(); }
        @Override public Optional<Payment> save(Payment next, Payment.State from, String detail) { return Optional.empty(); }
        @Override public Optional<Payment> lease(UUID id, String owner, Instant now, Duration length) {
            leaseAttempts.add(id);
            return Optional.empty();
        }
        @Override public void release(UUID id, String owner) { }
        @Override public List<UUID> due(Instant now, int limit) {
            dueAskedAt = now;
            dueLimit = limit;
            return dueIds;
        }
    }

    private static SagaWorker worker(StubStore store, Clock clock) {
        // The saga is never stepped because no lease is granted, so its ports can be null.
        SagaEngine engine = new SagaEngine(store, new PaymentSaga(null, null), clock, "worker-test", 5,
                Duration.ofMillis(200), Duration.ofSeconds(30), () -> 1.0);
        return new SagaWorker(store, engine, clock);
    }

    @Test
    void failureDrivingOnePaymentDoesNotStopTheRestOfTheBatch() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        StubStore store = new StubStore(List.of(a, b, c));

        assertThatCode(() -> worker(store, Clock.fixed(T0, ZoneOffset.UTC)).poll()).doesNotThrowAnyException();

        assertThat(store.leaseAttempts).containsExactly(a, b, c);
    }

    @Test
    void asksForDuePaymentsAtTheClockInstantInBatchesOfFifty() {
        StubStore store = new StubStore(List.of());

        worker(store, Clock.fixed(T0, ZoneOffset.UTC)).poll();

        assertThat(store.dueAskedAt).isEqualTo(T0);
        assertThat(store.dueLimit).isEqualTo(50);
        assertThat(store.leaseAttempts).isEmpty();
    }
}
