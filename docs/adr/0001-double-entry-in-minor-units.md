# ADR 0001: Double-entry bookkeeping, money as integer minor units

**Status:** accepted

## Context

A payments ledger has one job: never create, lose or duplicate money. Two classic ways to get
this wrong are storing balances as mutable numbers (a bug or race silently changes them, and
nothing records why), and using floating point, where `0.1 + 0.2 != 0.3`.

## Decision

- **Every movement is a journal entry of two or more postings** (debit or credit, account,
  positive amount). For each currency in an entry, debits equal credits. An FX conversion is
  four postings: debit payer USD, credit USD clearing, debit EUR clearing, credit payee EUR.
- **Balances are derived, not stored.** `account_balances.posted` is a cache of the sum of an
  account's postings. The `/v1/audit` endpoint and the `balance_drift` view recompute it and
  report any disagreement.
- **Money is a `long` count of minor units plus a currency** (`Money`, `Currency` with its
  scale). Parsing rejects extra precision (`"1.005" USD` is an error, never rounded). All
  arithmetic uses `Math.addExact`, so overflow throws instead of wrapping.
- **Accounts have a kind with a normal side.** Customer wallets are liabilities (we owe the
  customer), so a credit increases them; bank cash is an asset, so a debit increases it.
- **The rule is enforced twice.** `JournalEntry`'s constructor refuses unbalanced postings, and
  Postgres refuses them again with a deferred constraint trigger (see ADR 0002), so a bug in the
  Java code cannot get an unbalanced entry past the database.

## Consequences

- An invariant can be checked at any time: the trial balance must be zero for every currency.
  The property tests, the chaos runs and the Kafka reconciler all check it.
- Corrections are new reversing entries; history is never edited. The journal tables are
  append-only at the database level.
- Rounding happens in exactly one place, FX conversion, once, half-even (see `QuoteBook`).
