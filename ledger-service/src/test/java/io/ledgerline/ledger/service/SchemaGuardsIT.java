package io.ledgerline.ledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Proves the database rejects corrupt books on its own, by bypassing the application and
 * writing SQL directly. If a future bug in the Java code tried any of these, Postgres would
 * roll the transaction back.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(PostgresContainerConfig.class)
class SchemaGuardsIT {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PlatformTransactionManager txManager;

    UUID bank;
    UUID alice;

    @BeforeEach
    void accounts() {
        jdbc.sql("truncate outbox, idempotency_keys, holds, postings, journal_entries, account_balances, accounts").update();
        bank = UUID.randomUUID();
        alice = UUID.randomUUID();
        jdbc.sql("insert into accounts (id, owner_ref, currency, kind, policy, status) values (?, 'bank', 'USD', 'ASSET', 'UNBOUNDED', 'OPEN')").param(bank).update();
        jdbc.sql("insert into accounts (id, owner_ref, currency, kind, policy, status) values (?, 'alice', 'USD', 'LIABILITY', 'NON_NEGATIVE', 'OPEN')").param(alice).update();
    }

    private void inTx(Runnable sql) {
        new TransactionTemplate(txManager).executeWithoutResult(s -> sql.run());
    }

    private UUID entry() {
        UUID id = UUID.randomUUID();
        jdbc.sql("insert into journal_entries (id, posted_at, description) values (?, now(), 'test')").param(id).update();
        return id;
    }

    private void posting(UUID entry, int seq, UUID account, String currency, String side, long amount) {
        jdbc.sql("insert into postings values (?, ?, ?, ?, ?, ?)").params(entry, seq, account, currency, side, amount).update();
    }

    @Test
    void balancedEntryCommits() {
        inTx(() -> {
            UUID e = entry();
            posting(e, 1, bank, "USD", "DEBIT", 1000);
            posting(e, 2, alice, "USD", "CREDIT", 1000);
        });
        assertThat(jdbc.sql("select net from trial_balance where currency = 'USD'").query(Long.class).single()).isZero();
    }

    @Test
    void unbalancedEntryIsRolledBackAtCommit() {
        assertThatThrownBy(() -> inTx(() -> {
            UUID e = entry();
            posting(e, 1, bank, "USD", "DEBIT", 1000);
            posting(e, 2, alice, "USD", "CREDIT", 999);
        })).isInstanceOf(DataAccessException.class).rootCause().hasMessageContaining("unbalanced");
        assertThat(jdbc.sql("select count(*) from postings").query(Long.class).single()).isZero();
    }

    @Test
    void entryWithoutPostingsIsRejected() {
        assertThatThrownBy(() -> inTx(this::entry))
                .isInstanceOf(DataAccessException.class).rootCause().hasMessageContaining("has no postings");
    }

    @Test
    void postingCurrencyMustMatchAccount() {
        assertThatThrownBy(() -> inTx(() -> {
            UUID e = entry();
            posting(e, 1, bank, "EUR", "DEBIT", 5);
            posting(e, 2, alice, "EUR", "CREDIT", 5);
        })).isInstanceOf(DataAccessException.class);
    }

    @Test
    void journalIsAppendOnly() {
        UUID[] id = new UUID[1];
        inTx(() -> {
            id[0] = entry();
            posting(id[0], 1, bank, "USD", "DEBIT", 1000);
            posting(id[0], 2, alice, "USD", "CREDIT", 1000);
        });
        assertThatThrownBy(() -> jdbc.sql("update postings set amount = 1 where entry_id = ?").param(id[0]).update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .rootCause().hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("delete from journal_entries where id = ?").param(id[0]).update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .rootCause().hasMessageContaining("append-only");
    }
}
