-- Run manually (schema is managed outside the app; ddl-auto=validate).
ALTER TABLE app."user"
  ADD COLUMN IF NOT EXISTS notifications_enabled boolean NOT NULL DEFAULT true,
  ADD COLUMN IF NOT EXISTS notification_frequency text NOT NULL DEFAULT 'EVERY_TRANSACTION'
    CHECK (notification_frequency IN ('EVERY_TRANSACTION','ONCE','DAILY_DIGEST')),
  ADD COLUMN IF NOT EXISTS alert_threshold_percent integer NOT NULL DEFAULT 90
    CHECK (alert_threshold_percent BETWEEN 1 AND 100);

ALTER TABLE app.budget
  ADD COLUMN IF NOT EXISTS alert_period_start date,
  ADD COLUMN IF NOT EXISTS alert_threshold_sent boolean NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS last_over_alert_at timestamptz;
