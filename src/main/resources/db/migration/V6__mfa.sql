-- TOTP two-step verification (#28). A row with enabled_at NULL is an enrollment that was never confirmed.
CREATE TABLE IF NOT EXISTS app.user_mfa (
  user_id uuid PRIMARY KEY REFERENCES app."user"(id) ON DELETE CASCADE,
  secret_encrypted text NOT NULL,
  enabled_at timestamptz,
  -- last accepted TOTP time step; a code at or before it is a replay
  last_used_step bigint NOT NULL DEFAULT 0
);

-- Only hashes are stored; using a code deletes its row.
CREATE TABLE IF NOT EXISTS app.mfa_recovery_code (
  id uuid PRIMARY KEY,
  user_id uuid NOT NULL REFERENCES app."user"(id) ON DELETE CASCADE,
  code_hash text NOT NULL,
  CONSTRAINT mfa_recovery_code_user_hash_key UNIQUE (user_id, code_hash)
);
