create table app.spring_session (
                                    primary_id character(36) not null,
                                    session_id character(36) not null,
                                    creation_time bigint not null,
                                    last_access_time bigint not null,
                                    max_inactive_interval integer not null,
                                    expiry_time bigint not null,
                                    principal_name character varying(100) null,
                                    constraint spring_session_pk primary key (primary_id)
) TABLESPACE pg_default;

create unique INDEX IF not exists spring_session_ix1 on app.spring_session using btree (session_id) TABLESPACE pg_default;

create index IF not exists spring_session_ix2 on app.spring_session using btree (expiry_time) TABLESPACE pg_default;

create index IF not exists spring_session_ix3 on app.spring_session using btree (principal_name) TABLESPACE pg_default;