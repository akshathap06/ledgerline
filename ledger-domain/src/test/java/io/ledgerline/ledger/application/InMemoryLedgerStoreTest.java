package io.ledgerline.ledger.application;

import io.ledgerline.ledger.adapter.memory.InMemoryLedgerStore;
import io.ledgerline.ledger.application.port.LedgerStore;
import io.ledgerline.ledger.testing.LedgerStoreContract;

/** Runs the shared adapter contract against the in-memory reference store. */
class InMemoryLedgerStoreTest extends LedgerStoreContract {

    @Override
    protected LedgerStore newStore() {
        return new InMemoryLedgerStore();
    }
}
