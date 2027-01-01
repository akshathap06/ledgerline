# API error codes

Errors are [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) problem responses with a stable
machine-readable `code` property. The `type` URI points at this page with the code as the
fragment, so every code below has its own anchor.

```json
{
  "type": "https://github.com/akshathap06/ledgerline/blob/main/docs/errors.md#insufficient_funds",
  "title": "insufficient_funds",
  "status": 422,
  "detail": "...",
  "code": "insufficient_funds"
}
```

Clients should branch on `code` (or `status`), never on `detail`, which is human-readable and may
change.

| Code | HTTP | Meaning | Retry? |
| --- | --- | --- | --- |
| <a id="missing_header"></a>`missing_header` | 400 | `Idempotency-Key` header missing on a write | Fix the request |
| <a id="invalid_request"></a>`invalid_request` | 400 | Malformed body, unknown currency, too many decimals, `Idempotency-Key` over 255 characters | Fix the request |
| <a id="account_not_found"></a>`account_not_found` | 404 | No such account | No |
| <a id="hold_not_found"></a>`hold_not_found` | 404 | No such hold | No |
| <a id="account_already_exists"></a>`account_already_exists` | 409 | Opening an account id that exists | No (treat as success if it was yours) |
| <a id="account_not_open"></a>`account_not_open` | 409 | Account is frozen or closed | No |
| <a id="hold_not_pending"></a>`hold_not_pending` | 409 | Hold already captured or voided | No |
| <a id="hold_expired"></a>`hold_expired` | 409 | Hold passed its expiry before capture | No |
| <a id="idempotency_conflict"></a>`idempotency_conflict` | 422 | Key reused with a different request body | No |
| <a id="insufficient_funds"></a>`insufficient_funds` | 422 | Available balance (posted − holds) too low | No |
| <a id="currency_mismatch"></a>`currency_mismatch` | 422 | Amount currency differs from the account's | No |
| <a id="invalid_amount"></a>`invalid_amount` | 422 | Zero or negative amount | No |
| <a id="unbalanced_entry"></a>`unbalanced_entry` | 422 | Debits ≠ credits in some currency | No |
| <a id="capture_exceeds_hold"></a>`capture_exceeds_hold` | 422 | Capture larger than the hold | No |
| (any) | 5xx | Server or dependency failure | **Yes, with the same Idempotency-Key** |

A successful retry of an earlier request returns `200` (not `201`) with the original result and
the header `Idempotent-Replayed: true`.

## Accounts

- `POST /v1/accounts` needs `ownerRef` and `currency`; a missing or blank one is
  `invalid_request`. `kind` defaults to `LIABILITY` (a customer wallet) and `policy` to
  `NON_NEGATIVE`. Other kinds are `ASSET`, `EXPENSE`, `EQUITY` and `REVENUE`; other policies are
  `UNBOUNDED` (internal accounts such as the inflow account) and `OVERDRAFT`. An unknown kind or
  policy is `invalid_request`, and so is lower-case `"liability"`: the names are case-sensitive.
- `OVERDRAFT` requires `overdraftLimit`, a string holding a whole number of **minor units**
  (`"5000"` lets a USD account reach −50.00). A missing, non-numeric or negative limit is
  `invalid_request`; `"0"` behaves like `NON_NEGATIVE`.
- Opening an account takes no `Idempotency-Key`. To make it safe to retry, send your own UUID as
  `id`: a retry then gets `account_already_exists` (409), which means the first call succeeded.
  Without `id` the ledger generates one, so a blind retry opens a second account.

## Amounts

- An amount is `{"value": "<decimal string>", "currency": "<ISO code>"}`. Supported currencies
  are `USD`, `EUR`, `GBP`, `CAD` and `INR` (two decimals) and `JPY` (none). The code is
  case-sensitive: `"usd"` is `invalid_request`.
- `value` is parsed exactly, never rounded. `"12.3"`, `"12.30"` and `"1.23E+1"` are all 1230 USD
  minor units, but `"12.345"` USD or `"500.5"` JPY is `invalid_request` rather than being
  rounded to the nearest cent or yen. Trailing zeros past the scale are fine (`"12.300"` USD).
- Text that is not a number, or a value too large for a 64-bit count of minor units, is also
  `invalid_request`. A well-formed zero or negative value is `invalid_amount` (422).
- Responses always write amounts at the currency's scale as a plain decimal: `"12.30"` USD,
  `"500"` JPY, never exponent notation.

## Idempotency keys

- Keys are scoped per client: the ledger pairs the key with `X-Client-Id` (or `anonymous` when
  the header is absent), so two clients that both send `order-42` never collide.
- A key may be at most 255 characters; a longer one is refused with `invalid_request`.
- Two concurrent requests with the same key do not both write. The Postgres store takes a
  transaction-scoped advisory lock on the key, so the second request waits for the first to
  commit and then replays its result (or gets `idempotency_conflict` if its body differs).
- "Same body" means the same command after parsing, not the same bytes. The ledger stores a
  SHA-256 of a canonical form, so `"100.0"` and `"100.00"` match (both are 10000 minor units),
  and so do a hold with `ttlSeconds` left out and one with `600`. A different `description` on a
  transfer, a capture with `amount` left out versus the full amount spelled out, or the same key
  reused for a different kind of write (a transfer key on a hold) are all conflicts.
- A refused request records nothing. A write that ends in a 4xx such as `insufficient_funds`
  rolls back with its key, so retrying that key later is evaluated afresh rather than replaying
  the refusal.
- Keys do not expire. Stored keys are kept indefinitely, so a key reused months later still
  replays or conflicts; use a fresh key per logical operation.

## Holds

- **Expiry is exclusive.** A hold placed with `ttlSeconds` (default 600) can be captured only
  strictly before its `expiresAt`; a capture at that instant or later gets `hold_expired`.
- **Expired holds stay `PENDING`.** Nothing sweeps them: an expired hold simply stops reducing the
  available balance, so the funds are usable again without a void.
- **Capture amount is optional.** Leaving `amount` out captures the whole hold; a smaller amount
  captures part of it and releases the rest. A hold is captured at most once.
- **Retrying a capture** with the same `Idempotency-Key` replays the original entry (`200`); a
  capture under a new key on a hold that is already captured or voided gets `hold_not_pending`.
- **Void needs no `Idempotency-Key`** because it is idempotent by state: voiding a voided hold is
  `204` again, voiding a pending hold (expired or not) is `204`, and voiding a captured hold is
  `hold_not_pending`. The saga relies on that last case to switch from voiding to refunding.

## Payments API

The payments service answers request-level errors with the same codes and statuses:
`missing_header` (400), `invalid_request` (400, also for an unknown currency, a malformed UUID or
an amount with too many decimals) and `idempotency_conflict` (422). Its problem responses carry
`title` and `code` but no `type` link. `GET /v1/payments/{id}` for an unknown id is a bare `404`.

Business refusals are not HTTP errors here. A payment the ledger refuses is still accepted
(`201`, or `202` while in flight); it ends in state `FAILED`, or `MANUAL_REVIEW` if compensation
itself failed, and its `failure` field holds the reason:

| `failure` | Meaning |
| --- | --- |
| a ledger code above, e.g. `insufficient_funds` | The ledger refused a step; any hold was voided or the capture refunded |
| `fx_rejected` | The FX service refused the quote request |
| `quote_expired` | The FX quote expired on every re-quote attempt |
| `retries_exhausted` | A step kept failing transiently until the retry budget ran out |
| `<code>; compensation failed: <code>` | State `MANUAL_REVIEW`: the void or refund was refused too |
