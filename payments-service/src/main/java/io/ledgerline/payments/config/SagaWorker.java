package io.ledgerline.payments.config;

import io.ledgerline.payments.saga.Ports;
import io.ledgerline.payments.saga.SagaEngine;
import java.time.Clock;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Background recovery. Finishes payments whose synchronous drive stopped early (a transient
 * failure, a crash, a restart). Safe to run on every instance at once: leases keep workers off
 * each other's payments.
 */
@Component
@ConditionalOnProperty(name = "ledgerline.saga.worker.enabled", havingValue = "true", matchIfMissing = true)
class SagaWorker {

    private static final Logger LOG = LoggerFactory.getLogger(SagaWorker.class);

    private final Ports.Store store;
    private final SagaEngine engine;
    private final Clock clock;

    SagaWorker(Ports.Store store, SagaEngine engine, Clock clock) {
        this.store = store;
        this.engine = engine;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${ledgerline.saga.worker.poll-interval:500ms}")
    void poll() {
        for (UUID id : store.due(clock.instant(), 50)) {
            try {
                engine.drive(id);
            } catch (RuntimeException e) {
                LOG.warn("recovery of payment {} failed; will retry", id, e);
            }
        }
    }
}
