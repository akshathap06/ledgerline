-- Ledgerline schema.
--
-- The application enforces every ledger rule, and this schema enforces the critical ones again,
-- so a bug in the application cannot corrupt the books:
--   * a journal entry's postings must balance per currency (deferred constraint trigger),
--   * journal entries and postings are append-only (update/delete triggers),
--   * a posting's currency must match its account's currency (composite foreign key),
--   * amounts are strictly positive (check constraints).

create table accounts (
    id               uuid        primary key,
    owner_ref        text        not null,
    currency         char(3)     not null,
    kind             text        not null check (kind in ('ASSET', 'EXPENSE', 'LIABILITY', 'EQUITY', 'REVENUE')),
    policy           text        not null check (policy in ('NON_NEGATIVE', 'OVERDRAFT', 'UNBOUNDED')),
    overdraft_limit  bigint      not null default 0 check (overdraft_limit >= 0),
    status           text        not null check (status in ('OPEN', 'FROZEN', 'CLOSED')),
    created_at       timestamptz not null default now(),
    unique (id, currency)
);

-- Cached balance per account, measured on the account's normal side. It is a projection of the
-- postings table: the audit endpoint recomputes it from postings and reports any drift.
-- Writers lock this row (select ... for update) to serialize all changes to one account.
create table account_balances (
    account_id  uuid        primary key references accounts (id),
    posted      bigint      not null default 0,
    version     bigint      not null default 0,
    updated_at  timestamptz not null default now()
);

create table journal_entries (
    id           uuid        primary key,
    posted_at    timestamptz not null,
    description  text        not null
);

create table postings (
    entry_id    uuid     not null references journal_entries (id),
    seq         smallint not null,
    account_id  uuid     not null,
    currency    char(3)  not null,
    side        text     not null check (side in ('DEBIT', 'CREDIT')),
    amount      bigint   not null check (amount > 0),
    primary key (entry_id, seq),
    foreign key (account_id, currency) references accounts (id, currency)
);

create index postings_account_idx on postings (account_id);

create table holds (
    id          uuid        primary key,
    account_id  uuid        not null,
    currency    char(3)     not null,
    amount      bigint      not null check (amount > 0),
    created_at  timestamptz not null,
    expires_at  timestamptz not null,
    status      text        not null check (status in ('PENDING', 'CAPTURED', 'VOIDED')),
    foreign key (account_id, currency) references accounts (id, currency),
    check (expires_at > created_at)
);

create index holds_pending_idx on holds (account_id, expires_at) where status = 'PENDING';

create table idempotency_keys (
    client       text        not null,
    key          text        not null,
    fingerprint  char(64)    not null,
    result_id    text        not null,
    created_at   timestamptz not null,
    primary key (client, key)
);

-- Transactional outbox. Column names follow the Debezium outbox event router's defaults, so
-- the connector streams these rows to Kafka with no column mapping.
create table outbox (
    id             uuid        primary key,
    aggregatetype  text        not null,
    aggregateid    text        not null,
    type           text        not null,
    payload        jsonb       not null,
    created_at     timestamptz not null default now()
);

-- ---------------------------------------------------------------------------------------------
-- Double-entry guard. Deferred until commit, because an entry's postings are inserted one row
-- at a time and the entry is only balanced once all of them are in.

create function assert_entry_balanced() returns trigger
    language plpgsql as
$$
declare
    off record;
    legs int;
begin
    select count(*) into legs from postings where entry_id = new.entry_id;
    if legs < 2 then
        raise exception 'journal entry % has % posting(s); at least 2 are required', new.entry_id, legs
            using errcode = 'check_violation';
    end if;

    select currency, sum(case when side = 'DEBIT' then amount else -amount end) as net
      into off
      from postings
     where entry_id = new.entry_id
     group by currency
    having sum(case when side = 'DEBIT' then amount else -amount end) <> 0
     limit 1;

    if found then
        raise exception 'journal entry % is unbalanced: % off by % minor units', new.entry_id, off.currency, off.net
            using errcode = 'check_violation';
    end if;
    return null;
end;
$$;

create constraint trigger postings_balanced
    after insert on postings
    deferrable initially deferred
    for each row execute function assert_entry_balanced();

create function assert_entry_has_postings() returns trigger
    language plpgsql as
$$
begin
    if not exists (select 1 from postings where entry_id = new.id) then
        raise exception 'journal entry % has no postings', new.id using errcode = 'check_violation';
    end if;
    return null;
end;
$$;

create constraint trigger journal_entries_have_postings
    after insert on journal_entries
    deferrable initially deferred
    for each row execute function assert_entry_has_postings();

-- ---------------------------------------------------------------------------------------------
-- The journal is append-only. Corrections are made with reversing entries, never edits.

create function forbid_mutation() returns trigger
    language plpgsql as
$$
begin
    raise exception '% is append-only; post a reversing entry instead', tg_table_name
        using errcode = 'insufficient_privilege';
end;
$$;

create trigger journal_entries_append_only
    before update or delete on journal_entries
    for each row execute function forbid_mutation();

create trigger postings_append_only
    before update or delete on postings
    for each row execute function forbid_mutation();

-- ---------------------------------------------------------------------------------------------
-- Audit views.

-- Debits minus credits per currency across the whole journal. Every row must be zero.
create view trial_balance as
select currency,
       sum(case when side = 'DEBIT' then amount else 0 end)  as total_debits,
       sum(case when side = 'CREDIT' then amount else 0 end) as total_credits,
       sum(case when side = 'DEBIT' then amount else -amount end) as net
  from postings
 group by currency;

-- Accounts whose cached balance disagrees with the sum of their postings. Must be empty.
create view balance_drift as
select a.id as account_id,
       b.posted as cached,
       coalesce(sum(case
                        when (a.kind in ('ASSET', 'EXPENSE')) = (p.side = 'DEBIT') then p.amount
                        else -p.amount
                    end), 0) as from_postings
  from accounts a
  join account_balances b on b.account_id = a.id
  left join postings p on p.account_id = a.id
 group by a.id, b.posted
having b.posted <> coalesce(sum(case
                                    when (a.kind in ('ASSET', 'EXPENSE')) = (p.side = 'DEBIT') then p.amount
                                    else -p.amount
                                end), 0);
