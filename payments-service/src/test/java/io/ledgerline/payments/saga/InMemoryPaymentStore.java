package io.ledgerline.payments.saga;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** In-memory {@link Ports.Store} with the same lease and optimistic-version semantics as Postgres. */
final class InMemoryPaymentStore implements Ports.Store {

    record Lease(String owner, Instant until) {}

    record TransitionRecord(UUID payment, Payment.State from, Payment.State to, String detail) {}

    private final Map<UUID, Payment> payments = new HashMap<>();
    private final Map<String, UUID> byKey = new HashMap<>();
    private final Map<UUID, Lease> leases = new HashMap<>();
    final List<TransitionRecord> transitions = new ArrayList<>();

    @Override
    public synchronized Payment insertIfAbsent(Payment payment) {
        String key = payment.client() + "/" + payment.idempotencyKey();
        UUID existing = byKey.get(key);
        if (existing != null) {
            return payments.get(existing);
        }
        byKey.put(key, payment.id());
        payments.put(payment.id(), payment);
        return payment;
    }

    @Override
    public synchronized Optional<Payment> find(UUID id) {
        return Optional.ofNullable(payments.get(id));
    }

    @Override
    public synchronized Optional<Payment> save(Payment next, Payment.State from, String detail) {
        Payment current = payments.get(next.id());
        if (current == null || current.version() != next.version()) {
            return Optional.empty();
        }
        Payment stored = next.bumpVersion();
        payments.put(stored.id(), stored);
        transitions.add(new TransitionRecord(stored.id(), from, stored.state(), detail));
        return Optional.of(stored);
    }

    @Override
    public synchronized Optional<Payment> lease(UUID id, String owner, Instant now, Duration length) {
        Lease lease = leases.get(id);
        if (lease != null && lease.until().isAfter(now) && !lease.owner().equals(owner)) {
            return Optional.empty();
        }
        leases.put(id, new Lease(owner, now.plus(length)));
        return Optional.ofNullable(payments.get(id));
    }

    @Override
    public synchronized void release(UUID id, String owner) {
        leases.computeIfPresent(id, (k, lease) -> lease.owner().equals(owner) ? null : lease);
    }

    @Override
    public synchronized List<UUID> due(Instant now, int limit) {
        return payments.values().stream()
                .filter(p -> !p.state().terminal() && !p.nextAttemptAt().isAfter(now))
                .map(Payment::id)
                .limit(limit)
                .toList();
    }

    synchronized List<Payment> all() {
        return List.copyOf(payments.values());
    }
}
