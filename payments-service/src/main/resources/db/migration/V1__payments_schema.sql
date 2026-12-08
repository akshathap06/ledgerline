-- Payments saga state. One row per payment, plus an append-only log of every transition, so the
-- full history of any payment (including retries and compensation) can be reconstructed.

create table payments (
    id               uuid        primary key,
    client           text        not null,
    idempotency_key  text        not null,
    fingerprint      char(64)    not null,
    payer            uuid        not null,
    payee            uuid        not null,
    source_minor     bigint      not null check (source_minor > 0),
    source_currency  char(3)     not null,
    target_currency  char(3)     not null,
    state            text        not null check (state in ('PENDING', 'HELD', 'QUOTED', 'CAPTURED', 'COMPLETED',
                                                           'VOIDING', 'REVERSING', 'FAILED', 'MANUAL_REVIEW')),
    hold_id          uuid,
    quote_id         text,
    target_minor     bigint check (target_minor > 0),
    requotes         int         not null default 0,
    attempts         int         not null default 0,
    next_attempt_at  timestamptz not null,
    failure          text,
    version          bigint      not null default 0,
    lease_owner      text,
    lease_until      timestamptz,
    created_at       timestamptz not null,
    updated_at       timestamptz not null,
    unique (client, idempotency_key)
);

-- The recovery worker's query: non-terminal payments whose next attempt is due.
create index payments_due_idx on payments (next_attempt_at)
    where state not in ('COMPLETED', 'FAILED', 'MANUAL_REVIEW');

create table payment_transitions (
    payment_id  uuid        not null references payments (id),
    seq         bigserial,
    from_state  text        not null,
    to_state    text        not null,
    detail      text        not null,
    at          timestamptz not null default now(),
    primary key (payment_id, seq)
);
