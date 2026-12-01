create table app.budget_excluded_transactions (
                                                  budget_id uuid not null,
                                                  transaction_id uuid not null,
                                                  constraint budget_excluded_transactions_pkey primary key (budget_id, transaction_id),
                                                  constraint budget_excluded_transactions_budget_id_fkey foreign KEY (budget_id) references app.budget (id) on delete CASCADE,
                                                  constraint budget_excluded_transactions_transaction_id_fkey foreign KEY (transaction_id) references app.transaction (id) on delete CASCADE
) TABLESPACE pg_default;