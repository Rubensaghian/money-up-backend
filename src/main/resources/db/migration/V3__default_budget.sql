ALTER TABLE app.budget ADD COLUMN IF NOT EXISTS is_default boolean NOT NULL DEFAULT false;

-- Backfill: each user's first budget (by name) becomes their default.
UPDATE app.budget b SET is_default = true
WHERE b.id = (SELECT id FROM app.budget WHERE user_id = b.user_id ORDER BY name LIMIT 1)
  -- Production may have run this by hand already: never add a second default.
  AND NOT EXISTS (SELECT 1 FROM app.budget d WHERE d.user_id = b.user_id AND d.is_default);

CREATE UNIQUE INDEX IF NOT EXISTS budget_one_default_per_user ON app.budget (user_id) WHERE is_default;
