create table app.plaid_connection (
                                      id uuid not null default gen_random_uuid (),
                                      user_id uuid not null default gen_random_uuid (),
                                      item_id character varying not null default ''::character varying,
                                      access_token_encrypted character varying not null default ''::character varying,
                                      institution_id text null,
                                      institution_name text null,
                                      accounts_last_fetched_at timestamp with time zone null,
                                      cursor text null,
                                      error_code text null,
                                      transactions_synced_at timestamp with time zone null,
                                      transactions_failed_at timestamp with time zone null,
                                      constraint plaid_connection_pkey primary key (id),
                                      constraint plaid_connection_user_id_fkey foreign KEY (user_id) references app."user" (id) on update CASCADE on delete CASCADE
) TABLESPACE pg_default;