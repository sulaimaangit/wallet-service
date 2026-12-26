create table users (
    id            uuid primary key default gen_random_uuid(),
    username      varchar(40) not null unique,
    password_hash text        not null,
    created_at    timestamptz not null default now()
);

-- All amounts are whole paise. 100 paise = 1 rupee.
create table accounts (
    id            uuid primary key default gen_random_uuid(),
    owner_id      uuid references users,
    name          varchar(60) not null,
    -- A copy of the ledger total, so a balance does not need a sum over the whole history.
    balance_paise bigint,
    created_at    timestamptz not null default now(),

    -- The last line of defence: even a bug cannot take a customer below zero.
    constraint balance_not_negative check (balance_paise >= 0),
    -- Only the outside world has no owner. It has no stored balance either: every deposit
    -- and withdrawal would have to wait for that one row.
    constraint owner_and_balance_go_together check ((owner_id is null) = (balance_paise is null))
);

create index accounts_by_owner on accounts (owner_id);

-- Where deposits come from and withdrawals go to. Real money would use a bank account here.
insert into accounts (id, name) values ('00000000-0000-0000-0000-000000000000', 'Outside world');

create table transactions (
    id         uuid primary key default gen_random_uuid(),
    type       varchar(10) not null check (type in ('DEPOSIT', 'WITHDRAWAL', 'TRANSFER')),
    created_at timestamptz not null default now()
);

-- The ledger. Each transaction has one entry taking money out of an account and one putting
-- the same amount into another.
create table entries (
    id                  bigint generated always as identity primary key,
    transaction_id      uuid   not null references transactions,
    account_id          uuid   not null references accounts,
    amount_paise        bigint not null check (amount_paise <> 0),
    balance_after_paise bigint check (balance_after_paise >= 0),
    unique (transaction_id, account_id)
);

create index entries_by_account on entries (account_id, id desc);

-- One row per request that moved money. The primary key makes a repeat impossible.
create table idempotency_keys (
    user_id        uuid        not null references users,
    key            varchar(80) not null,
    -- What was asked for, to notice a key that is reused for something else.
    request        text        not null,
    transaction_id uuid references transactions,
    created_at     timestamptz not null default now(),
    primary key (user_id, key)
);

-- Double entry: checked when the transaction commits, after both entries are in.
create function check_transaction_adds_up() returns trigger language plpgsql as $$
begin
    if (select count(*) <> 2 or sum(amount_paise) <> 0 from entries where transaction_id = new.id) then
        raise exception 'Transaction % does not have two entries that add up to zero', new.id;
    end if;
    return null;
end $$;

create constraint trigger transaction_adds_up
    after insert on transactions
    deferrable initially deferred
    for each row execute function check_transaction_adds_up();

-- Immutable: a mistake is corrected with a new transaction, never by changing history.
create function refuse_change() returns trigger language plpgsql as $$
begin
    raise exception 'The ledger is append-only: % on % refused', tg_op, tg_table_name;
end $$;

create trigger entries_are_immutable before update or delete or truncate on entries
    for each statement execute function refuse_change();
create trigger transactions_are_immutable before update or delete or truncate on transactions
    for each statement execute function refuse_change();

-- Must always be empty. Lists accounts whose stored balance differs from the ledger.
create view ledger_mismatches as
select a.id, a.balance_paise, coalesce(sum(e.amount_paise), 0) as ledger_paise
from accounts a
left join entries e on e.account_id = a.id
where a.balance_paise is not null
group by a.id
having a.balance_paise <> coalesce(sum(e.amount_paise), 0);
