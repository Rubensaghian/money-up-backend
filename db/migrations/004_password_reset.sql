-- Run manually (schema is managed outside the app; ddl-auto=validate).
CREATE TABLE IF NOT EXISTS app.password_reset_token (
  id uuid PRIMARY KEY,
  user_id uuid NOT NULL REFERENCES app."user"(id) ON DELETE CASCADE,
  token_hash text NOT NULL UNIQUE,
  expires_at timestamptz NOT NULL,
  used_at timestamptz
);
