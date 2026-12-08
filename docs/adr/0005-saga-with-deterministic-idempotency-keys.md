# ADR 0005: Orchestrated saga with idempotency keys derived from payment id + step

**Status:** accepted

## Context

A cross-currency payment touches three systems: reserve the payer's funds (ledger), lock a rate
(FX over gRPC), capture, then settle (ledger again). There is no distributed transaction across
them. Any call can time out, and a timeout says nothing about whether the other side committed.
The payments process itself can die at any instruction.

## Decision

An **orchestrated saga**, persisted in the payments database, one step per state:

```
PENDING ─hold→ HELD ─quote→ QUOTED ─capture→ CAPTURED ─settle→ COMPLETED
```

with compensation: `VOIDING` releases an uncaptured hold; `REVERSING` refunds money already
captured into clearing. `MANUAL_REVIEW` is reached only if a compensation itself fails.

The key decision is that **every ledger write uses the idempotency key
`payment:<id>:<step>`**. If the process crashes after the ledger committed a capture but before
the saga recorded `CAPTURED`, the next worker re-runs the capture with the same key; the ledger
recognises it and returns the original result instead of moving money again. Retrying is
therefore *always* safe, which turns "did that call succeed?" from a hard question into one that
never needs answering.

Supporting mechanisms:

- **Failure classification.** A 4xx problem response is a business refusal → `Permanent` →
  compensate. A 5xx, timeout or connection error is `Transient` → retry with exponential backoff
  and full jitter, up to a limit, then compensate.
- **Leases + optimistic versions.** One worker drives a payment at a time (a lease that expires
  if the worker dies). Each transition is written `where version = ?`, so a worker whose lease
  lapsed mid-step cannot overwrite newer state.
- **Recovery worker.** Any instance polls for due, unleased, non-terminal payments.
- **Quotes expire.** If a quote dies before capture, the saga requotes (up to 3 times).
- **Edge case handled:** if a capture committed but the saga later decides to void (for example
  after requotes are exhausted), `voidHold` reports `hold_not_pending`, and the saga switches to
  refunding from clearing instead of stranding the money.

## Consequences

- `SagaChaosProperties` (jqwik) drives payments through dropped requests, *lost responses after
  commit*, and process crashes between a ledger write and its save, then checks every wallet to
  the cent. Planting a bug (a random suffix on the key) makes it fail immediately.
- The browser demo shows the same thing interactively, including the bug.
- The saga is pure Java (ArchUnit enforces no Spring, JDBC, HTTP or gRPC types), so it is
  tested in milliseconds with the real ledger core in memory.
