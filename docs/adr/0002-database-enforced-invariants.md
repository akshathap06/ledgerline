# ADR 0002: The database enforces the ledger's invariants too

**Status:** accepted

## Context

Application code changes often; a schema changes rarely. If the only thing stopping an
unbalanced entry is a Java constructor, then one refactor, one new code path, or one engineer
running SQL by hand can corrupt the books, and nobody notices until an audit.

## Decision

`V1__ledger_schema.sql` encodes the rules that must never break:

| Rule | Mechanism |
| --- | --- |
| Each entry balances per currency | `postings_balanced`: a `constraint trigger ... deferrable initially deferred`. Postings are inserted one row at a time, so the check runs at commit, when the entry is complete. |
| Each entry has at least 2 postings, and every entry has postings | The same trigger, plus `journal_entries_have_postings` |
| The journal is append-only | `before update or delete` triggers raise `restrict_violation` |
| Posting currency matches the account | Composite foreign key `(account_id, currency) → accounts(id, currency)` |
| Amounts are positive | `check (amount > 0)` |

`SchemaGuardsIT` proves each rule by **bypassing the application** and writing raw SQL, then
asserting that Postgres rolls the transaction back.

## Consequences

- The deferred trigger costs one aggregate per posting at commit time. Entries have 2 to 4
  postings, so this is cheap, and the k6 numbers in the README include it.
- The error code matters: `restrict_violation` (class 23) makes Spring raise
  `DataIntegrityViolationException`. An earlier draft used `insufficient_privilege` (class 42),
  which Spring reports as "bad SQL grammar"; CI caught the misleading error.
