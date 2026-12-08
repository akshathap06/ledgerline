package io.ledgerline.payments.config;

import io.ledgerline.payments.saga.Payment;
import io.ledgerline.payments.saga.Ports;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Counts saga transitions ({@code ledgerline_payments_transitions_total{from,to}}) without the
 * saga knowing about metrics. Retries show up as a transition from a state to itself.
 */
final class MeteredPaymentStore implements Ports.Store {

    private final Ports.Store delegate;
    private final MeterRegistry meters;

    MeteredPaymentStore(Ports.Store delegate, MeterRegistry meters) {
        this.delegate = delegate;
        this.meters = meters;
    }

    @Override
    public Optional<Payment> save(Payment next, Payment.State from, String detail) {
        Optional<Payment> saved = delegate.save(next, from, detail);
        saved.ifPresent(p -> Counter.builder("ledgerline.payments.transitions")
                .description("Payment saga state transitions")
                .tag("from", from.name())
                .tag("to", p.state().name())
                .register(meters)
                .increment());
        return saved;
    }

    @Override
    public Payment insertIfAbsent(Payment payment) {
        return delegate.insertIfAbsent(payment);
    }

    @Override
    public Optional<Payment> find(UUID id) {
        return delegate.find(id);
    }

    @Override
    public Optional<Payment> lease(UUID id, String owner, Instant now, Duration length) {
        return delegate.lease(id, owner, now, length);
    }

    @Override
    public void release(UUID id, String owner) {
        delegate.release(id, owner);
    }

    @Override
    public List<UUID> due(Instant now, int limit) {
        return delegate.due(now, limit);
    }
}
