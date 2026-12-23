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

## Reading the report

- `GET /v1/reconciliation` returns the stream-side view: `streamState`, `entries` (distinct
  entries folded), `duplicatesDropped`, `anomalies`, and per-currency `debits`, `credits` and
  `net` in minor units.
- `GET /v1/reconciliation/compare` adds the ledger's `/v1/audit` body under `ledger` and lists
  `differences` as `USD: ledger <debits>/<credits> vs stream <debits>/<credits>`. `matches` is
  true only when there are no differences, `anomalies` is 0 and the ledger reports `balanced`.
- Both answer `503` with an empty body until the stream is `RUNNING`, for example while a
  restarted pod restores its stores or rebalances. Poll again rather than treating it as drift.
- Differences are checked for every currency in the ledger's trial balance. A currency seen
  only on the stream side shows up in `stream.currencies` but not in `differences`.
