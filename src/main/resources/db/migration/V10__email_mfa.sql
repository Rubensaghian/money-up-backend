-- Two-step codes are emailed now, so a user_mfa row no longer has an authenticator secret.
-- secret_encrypted, last_used_step and mfa_recovery_code are unused; drop them in a later release.
ALTER TABLE app.user_mfa ALTER COLUMN secret_encrypted DROP NOT NULL;
