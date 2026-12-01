create table app.transaction (
                                 id uuid not null default gen_random_uuid (),
                                 plaid_transaction_id text not null,
                                 account_id uuid not null default gen_random_uuid (),
                                 amount numeric not null,
                                 iso_currency_code text null,
                                 unofficial_currency_code text null,
                                 datetime timestamp without time zone null default now(),
                                 date date null,
                                 pending boolean not null,
                                 pending_transaction_id text null,
                                 merchant_name text null,
                                 constraint transaction_pkey primary key (id),
                                 constraint transaction_account_plaid_key unique (account_id, plaid_transaction_id),
                                 constraint transaction_account_id_fkey foreign KEY (account_id) references app.accounts (id) on update CASCADE on delete CASCADE
) TABLESPACE pg_default;

create index IF not exists transaction_account_date_idx on app.transaction using btree (account_id, date) TABLESPACE pg_default;