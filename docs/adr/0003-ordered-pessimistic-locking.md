# ADR 0003: Pessimistic row locks, taken in a global order

**Status:** accepted

## Context

A transfer reads the payer's available balance, checks it, then writes. Two concurrent
transfers from the same wallet can both read 100, both pass a "spend 80" check, and overdraw.
The usual options:

1. `SERIALIZABLE` isolation: correct, but conflicting transactions abort and must be retried,
   and hot accounts (a merchant, a clearing account) abort constantly.
2. Optimistic concurrency (version column, retry on conflict): same retry storm on hot rows.
3. Pessimistic locks (`select ... for update`): conflicting writers wait instead of failing.

## Decision

Option 3, with two details that make it safe:

- **Lock order.** Every transaction locks the accounts it touches in ascending account-id order
  (`LedgerStore.inTransaction` takes a `SortedSet<AccountId>`). A→B and B→A transfers then lock
  in the same order and cannot deadlock. The Postgres adapter locks one row at a time in Java's
  order, not with `ORDER BY ... FOR UPDATE`, so the order does not depend on Postgres's UUID
  collation matching Java's `UUID.compareTo`.
- **Idempotency key first.** Before the account rows, the transaction takes
  `pg_advisory_xact_lock(hashtextextended(client/key))`. Two concurrent retries of the same
  request queue on that lock, and the second sees the first's committed result.

The check-then-write runs while the locks are held, against `posted − active holds`.

## Consequences

- `concurrentTransfersNeitherDeadlockNorOverdraw` in the shared contract runs 8 threads
  transferring in both directions between 8 wallets, against both the in-memory store and real
  Postgres. Without ordered locks it deadlocks; without the locked check it overdraws.
- Throughput on a single hot account is bounded by one transaction at a time. For a real
  high-volume merchant account the standard fix is to shard it into N sub-accounts, which the
  model supports since balances are just sums of postings.
