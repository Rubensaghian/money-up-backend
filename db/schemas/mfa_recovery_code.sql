create table app.mfa_recovery_code (
    id uuid not null,
    user_id uuid not null,
    code_hash text not null,
    constraint mfa_recovery_code_pkey primary key (id),
    constraint mfa_recovery_code_user_hash_key unique (user_id, code_hash),
    constraint mfa_recovery_code_user_id_fkey foreign KEY (user_id) references app."user" (id) on delete CASCADE
) TABLESPACE pg_default;
