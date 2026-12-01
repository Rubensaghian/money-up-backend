-- Run manually (schema is managed outside the app; ddl-auto=validate).
-- Kept out of app."user" so every login/session lookup doesn't load the image.
CREATE TABLE IF NOT EXISTS app.user_profile_picture (
  user_id uuid PRIMARY KEY REFERENCES app."user"(id) ON DELETE CASCADE,
  content_type text NOT NULL,
  data bytea NOT NULL
);
