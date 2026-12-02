create table app.user_mfa (
    user_id uuid not null,
    secret_encrypted text not null,
    enabled_at timestamp with time zone null,
    last_used_step bigint not null default 0,
    constraint user_mfa_pkey primary key (user_id),
    constraint user_mfa_user_id_fkey foreign KEY (user_id) references app."user" (id) on delete CASCADE
) TABLESPACE pg_default;
