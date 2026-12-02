create table app.budget (
                            id uuid not null default gen_random_uuid (),
                            user_id uuid not null default gen_random_uuid (),
                            "interval" text not null,
                            amount numeric not null,
                            name text not null,
                            currency_code text not null default 'USD'::text,
                            alert_period_start date null,
                            alert_threshold_sent boolean not null default false,
                            last_over_alert_at timestamp with time zone null,
                            is_default boolean not null default false,
                            constraint "Budget_pkey" primary key (id),
                            constraint budget_user_id_fkey foreign KEY (user_id) references app."user" (id) on update CASCADE on delete CASCADE
) TABLESPACE pg_default;

create index IF not exists budget_user_id_idx on app.budget using btree (user_id) TABLESPACE pg_default;

create unique index IF not exists budget_one_default_per_user on app.budget using btree (user_id) TABLESPACE pg_default
    where is_default;
