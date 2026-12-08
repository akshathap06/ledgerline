package io.ledgerline.ledger.service;

import io.ledgerline.ledger.application.port.LedgerStore;
import io.ledgerline.ledger.service.postgres.PostgresLedgerStore;
import io.ledgerline.ledger.testing.LedgerStoreContract;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Runs the exact contract the in-memory store passes, against real Postgres: idempotency,
 * holds, policies, and the concurrent opposite-direction transfer test that would deadlock or
 * overdraw without ordered row locks.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(PostgresContainerConfig.class)
class PostgresLedgerStoreIT extends LedgerStoreContract {

    @Autowired
    PostgresLedgerStore store;

    @Autowired
    JdbcClient jdbc;

    @Override
    protected LedgerStore newStore() {
        jdbc.sql("truncate outbox, idempotency_keys, holds, postings, journal_entries, account_balances, accounts").update();
        return store;
    }
}
