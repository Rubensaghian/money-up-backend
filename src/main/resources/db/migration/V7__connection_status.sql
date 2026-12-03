ALTER TABLE app.plaid_connection
    ADD COLUMN IF NOT EXISTS error_code text,
    ADD COLUMN IF NOT EXISTS transactions_synced_at timestamptz,
    ADD COLUMN IF NOT EXISTS transactions_failed_at timestamptz;
