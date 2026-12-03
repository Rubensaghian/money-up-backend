create table app."user" (
                            id uuid not null default gen_random_uuid (),
                            created_at timestamp with time zone not null default now(),
                            password_hash character varying not null,
                            email character varying not null,
                            username character varying not null,
                            updated_at timestamp with time zone null default now(),
                            notifications_enabled boolean not null default true,
                            notification_frequency text not null default 'EVERY_TRANSACTION'::text,
                            alert_threshold_percent integer not null default 90,
                            constraint users_pkey primary key (id),
                            constraint users_email_key unique (email),
                            constraint users_username_key unique (username),
                            constraint user_alert_threshold_percent_check check (
                                (
                                    (alert_threshold_percent >= 1)
                                        and (alert_threshold_percent <= 100)
                                    )
                                ),
                            constraint user_notification_frequency_check check (
                                (
                                    notification_frequency = any (
                                                                  array[
                                                                      'EVERY_TRANSACTION'::text,
                                                                  'ONCE'::text,
                                                                  'DAILY_DIGEST'::text
        ]
                                        )
                                    )
                                )
) TABLESPACE pg_default;

create unique index user_email_lower_key on app."user" (lower(email));