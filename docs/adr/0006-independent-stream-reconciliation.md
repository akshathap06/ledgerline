# ADR 0006: An independent reconciler rebuilds the books from Kafka

**Status:** accepted

## Context

Tests prove the code is correct in the scenarios we thought of. In production you also want a
continuous, independent check: two systems computing the same numbers from different sources,
and an alarm when they disagree.

## Decision

A **Kafka Streams** application consumes `ledger.journal_entry` (produced by Debezium from the
outbox) and, in local RocksDB state stores backed by changelog topics:

1. **Dedupes by entry id**, because Debezium is at-least-once. Entries are keyed by id, so an
   entry and all its redeliveries land on the same partition and the same store shard.
2. **Checks each entry balances per currency**; any that does not goes to `ledger.anomalies`.
3. **Folds postings** into per-currency debit/credit totals and per-account balances.

`processing.guarantee=exactly_once_v2` makes each store update atomic with its input offset
commit, so a crash cannot double-count. `/v1/reconciliation/compare` puts the stream's totals
next to the ledger's own `/v1/audit` (computed from Postgres) and reports differences. Gauges
for anomalies and dropped duplicates are exported to Prometheus.

## Consequences

- State stores are sharded per partition. A report has to **sum across shards**; reading a key
  with `store.get` returns only one shard's value. The first e2e run caught exactly this bug:
  the stream had processed every event, but the report under-counted.
- RocksDB is a native library: the Alpine image needs `libstdc++` (also caught by e2e).
- A dead stream thread does not heal itself, so the stream state is part of both the readiness
  and the liveness health groups; Kubernetes restarts the pod.
