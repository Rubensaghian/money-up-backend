-- Schema as it was before V1. Runs only on an empty database: existing ones are baselined at 0.
create table app."user" (
    id uuid not null default gen_random_uuid(),
    created_at timestamptz not null default now(),
    password_hash varchar not null,
    email varchar not null,
    username varchar not null,
    updated_at timestamptz default now(),
    constraint users_pkey primary key (id),
    constraint users_email_key unique (email),
    constraint users_username_key unique (username)
);

create table app.plaid_connection (
    id uuid not null default gen_random_uuid(),
    user_id uuid not null default gen_random_uuid(),
    item_id varchar not null default '',
    access_token_encrypted varchar not null default '',
    institution_id text,
    institution_name text,
    accounts_last_fetched_at timestamptz,
    cursor text,
    constraint plaid_connection_pkey primary key (id),
    constraint plaid_connection_user_id_fkey foreign key (user_id) references app."user" (id) on update cascade on delete cascade
);

create table app.accounts (
    id uuid not null default gen_random_uuid(),
    plaid_connection_id uuid not null,
    plaid_account_id text not null,
    name text not null,
    official_name text,
    mask text,
    account_type text,
    subtype text,
    current_balance numeric,
    available_balance numeric,
    iso_currency_code text,
    unofficial_currency_code text,
    active boolean not null default true,
    last_fetched_at timestamptz not null,
    constraint accounts_pkey primary key (id),
    constraint accounts_connection_account_key unique (plaid_connection_id, plaid_account_id),
    constraint accounts_plaid_connection_id_fkey foreign key (plaid_connection_id) references app.plaid_connection (id) on update cascade on delete cascade
);

create table app.transaction (
    id uuid not null default gen_random_uuid(),
    plaid_transaction_id text not null,
    account_id uuid not null default gen_random_uuid(),
    amount numeric not null,
    iso_currency_code text,
    unofficial_currency_code text,
    datetime timestamp default now(),
    date date,
    pending boolean not null,
    pending_transaction_id text,
    merchant_name text,
    constraint transaction_pkey primary key (id),
    constraint transaction_account_plaid_key unique (account_id, plaid_transaction_id),
    constraint transaction_account_id_fkey foreign key (account_id) references app.accounts (id) on update cascade on delete cascade
);
create index transaction_account_date_idx on app.transaction (account_id, date);

create table app.budget (
    id uuid not null default gen_random_uuid(),
    user_id uuid not null default gen_random_uuid(),
    "interval" text not null,
    amount numeric not null,
    name text not null,
    currency_code text not null default 'USD',
    constraint "Budget_pkey" primary key (id),
    constraint budget_user_id_fkey foreign key (user_id) references app."user" (id) on update cascade on delete cascade
);
create index budget_user_id_idx on app.budget (user_id);

create table app.budget_accounts (
    budget_id uuid not null default gen_random_uuid(),
    account_id uuid not null default gen_random_uuid(),
    constraint budget_accounts_pkey primary key (budget_id, account_id),
    constraint budget_accounts_account_id_fkey foreign key (account_id) references app.accounts (id) on update cascade on delete cascade,
    constraint budget_accounts_budget_id_fkey foreign key (budget_id) references app.budget (id) on update cascade on delete cascade
);

create table app.budget_excluded_transactions (
    budget_id uuid not null,
    transaction_id uuid not null,
    constraint budget_excluded_transactions_pkey primary key (budget_id, transaction_id),
    constraint budget_excluded_transactions_budget_id_fkey foreign key (budget_id) references app.budget (id) on delete cascade,
    constraint budget_excluded_transactions_transaction_id_fkey foreign key (transaction_id) references app.transaction (id) on delete cascade
);
