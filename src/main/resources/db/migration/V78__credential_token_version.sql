-- A version number on each login, carried in its access tokens and bumped when the password is reset.
-- An access token whose version no longer matches is refused, which is what ends the up-to-60-minute
-- tail a stolen access token used to keep after a reset.
--
-- Nullable with no default, so this rewrites nothing and the previous image's inserts still work.
-- NULL reads as version 0, and tokens issued before this release carry no version and also read as 0,
-- so nobody is signed out by the rollout: a token only stops working once its login has been bumped.
--
-- Its own migration, and so its own transaction, because every authenticated request reads this table.
-- It should hold this lock for as short a time as possible and not while V77 waits for other tables.
-- See V77 for lock_timeout and for the to_regclass guard.
SET LOCAL lock_timeout = '5s';

DO $$
BEGIN
    IF to_regclass('public.auth_credentials') IS NOT NULL THEN
        ALTER TABLE auth_credentials
            ADD COLUMN IF NOT EXISTS token_version INTEGER;
    END IF;
END $$;
