create table app.budget_accounts (
                                     budget_id uuid not null default gen_random_uuid (),
                                     account_id uuid not null default gen_random_uuid (),
                                     constraint budget_accounts_pkey primary key (budget_id, account_id),
                                     constraint budget_accounts_account_id_fkey foreign KEY (account_id) references app.accounts (id) on update CASCADE on delete CASCADE,
                                     constraint budget_accounts_budget_id_fkey foreign KEY (budget_id) references app.budget (id) on update CASCADE on delete CASCADE
) TABLESPACE pg_default;