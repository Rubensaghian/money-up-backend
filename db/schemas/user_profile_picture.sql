create table app.user_profile_picture (
    user_id uuid not null,
    content_type text not null,
    data bytea not null,
    constraint user_profile_picture_pkey primary key (user_id),
    constraint user_profile_picture_user_id_fkey foreign KEY (user_id) references app."user" (id) on delete CASCADE
) TABLESPACE pg_default;
