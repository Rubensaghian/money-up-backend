create table app.accounts (
                              id uuid not null default gen_random_uuid (),
                              plaid_connection_id uuid not null,
                              plaid_account_id text not null,
                              name text not null,
                              official_name text null,
                              mask text null,
                              account_type text null,
                              subtype text null,
                              current_balance numeric null,
                              available_balance numeric null,
                              iso_currency_code text null,
                              unofficial_currency_code text null,
                              active boolean not null default true,
                              last_fetched_at timestamp with time zone not null,
                              constraint accounts_pkey primary key (id),
                              constraint accounts_connection_account_key unique (plaid_connection_id, plaid_account_id),
                              constraint accounts_plaid_connection_id_fkey foreign KEY (plaid_connection_id) references app.plaid_connection (id) on update CASCADE on delete CASCADE
) TABLESPACE pg_default;