create table app.password_reset_token (
    id uuid not null,
    user_id uuid not null,
    token_hash text not null,
    expires_at timestamp with time zone not null,
    used_at timestamp with time zone null,
    constraint password_reset_token_pkey primary key (id),
    constraint password_reset_token_token_hash_key unique (token_hash),
    constraint password_reset_token_user_id_fkey foreign KEY (user_id) references app."user" (id) on delete CASCADE
) TABLESPACE pg_default;
