-- Emails are stored lower case. Accounts that differ only by case must be merged or renamed by hand first.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM app."user" GROUP BY lower(email) HAVING count(*) > 1) THEN
        RAISE EXCEPTION 'Accounts share an email apart from letter case: resolve them, then deploy again';
    END IF;
END $$;

UPDATE app."user" SET email = lower(email) WHERE email <> lower(email);

CREATE UNIQUE INDEX IF NOT EXISTS user_email_lower_key ON app."user" (lower(email));
