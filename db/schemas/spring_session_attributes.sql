create table app.spring_session_attributes (
                                               session_primary_id character(36) not null,
                                               attribute_name character varying(200) not null,
                                               attribute_bytes bytea not null,
                                               constraint spring_session_attributes_pk primary key (session_primary_id, attribute_name),
                                               constraint spring_session_attributes_fk foreign KEY (session_primary_id) references app.spring_session (primary_id) on delete CASCADE
) TABLESPACE pg_default;