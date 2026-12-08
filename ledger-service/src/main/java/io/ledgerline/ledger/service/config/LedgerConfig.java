package io.ledgerline.ledger.service.config;

import io.ledgerline.ledger.application.LedgerService;
import io.ledgerline.ledger.application.UuidV7;
import io.ledgerline.ledger.service.postgres.OutboxSerializer;
import io.ledgerline.ledger.service.postgres.PostgresLedgerStore;
import java.time.Clock;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

/** Wires the framework-free ledger core to its Postgres adapter. */
@Configuration(proxyBeanMethods = false)
class LedgerConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    Supplier<UUID> idGenerator(Clock clock) {
        return new UuidV7(clock);
    }

    @Bean
    PostgresLedgerStore ledgerStore(JdbcClient jdbc, PlatformTransactionManager txManager, Supplier<UUID> ids) {
        return new PostgresLedgerStore(jdbc, txManager, new OutboxSerializer(), ids);
    }

    @Bean
    LedgerService ledgerService(PostgresLedgerStore store, Clock clock, Supplier<UUID> ids) {
        return new LedgerService(store, clock, ids);
    }
}
