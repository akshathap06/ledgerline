# ADR 0004: Transactional outbox, streamed to Kafka by Debezium

**Status:** accepted

## Context

Downstream systems (here, the reconciler) need an event for every committed journal entry. The
naive approach, committing to Postgres and then publishing to Kafka, is a *dual write*: if the
process dies between the two, the entry exists with no event; if publishing happens first, an
event can exist for a rolled-back entry.

## Decision

- The ledger writes the event as a row in an `outbox` table **in the same database
  transaction** as the postings. The event exists if and only if the entry committed.
- **Debezium** reads the outbox from Postgres's write-ahead log (logical replication,
  `pgoutput`) and its **outbox event router** publishes each row to `ledger.<aggregatetype>`,
  keyed by `aggregateid`, so all events for one entry land on one partition in order.
- The JSON payload is a public contract with explicit payload records (`OutboxSerializer`),
  never a serialized domain class, so a refactor cannot silently change the wire format.

## Consequences

- Debezium delivers **at least once**: after a connector restart it can replay events. Consumers
  must be idempotent. The reconciler dedupes by entry id (ADR 0006).
- Postgres needs `wal_level=logical` and a replication slot. In AWS this is the
  `rds.logical_replication` parameter in `infra/terraform/data.tf`.
- Publishing lag is decoupled from request latency: a slow Kafka never slows a transfer.
