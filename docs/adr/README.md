# Architecture decision records

Each record explains one design choice: the problem, the options considered, what was chosen
and what it costs. They are short and meant to be read in order; later records build on the
ledger model from ADR 0001.

| ADR | Decision | Status |
| --- | --- | --- |
| [0001](0001-double-entry-in-minor-units.md) | Double-entry journal entries; balances derived from postings; money as `long` minor units plus a currency | accepted |
| [0002](0002-database-enforced-invariants.md) | Postgres enforces balancing, append-only journal and other rules with constraints and triggers, independent of the app | accepted |
| [0003](0003-ordered-pessimistic-locking.md) | `select ... for update` on each account in ascending id order instead of `SERIALIZABLE` or optimistic retries | accepted |
| [0004](0004-transactional-outbox-and-cdc.md) | Events written to an outbox table in the same transaction, published to Kafka by Debezium | accepted |
| [0005](0005-saga-with-deterministic-idempotency-keys.md) | Orchestrated payment saga whose ledger calls use keys derived from payment id + step, so retries replay | accepted |
| [0006](0006-independent-stream-reconciliation.md) | A Kafka Streams reconciler rebuilds totals from the event stream and compares them with the ledger's audit | accepted |

## Adding a record

Copy the shape of an existing one: a `**Status:**` line, then `## Context`, `## Decision` and
`## Consequences`. Number it with the next four-digit id. If it replaces an earlier decision,
mark the old one `superseded by ADR NNNN` rather than editing its reasoning, and add a row here.
