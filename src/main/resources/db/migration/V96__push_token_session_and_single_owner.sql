-- A device's push token belongs to the account signed in on that device, and to nobody else.
--
-- Pushes reached the wrong person in two ways. Registering keyed on (user, device type) only, so when a
-- second account signed in on a phone the first account kept its row, and its order updates and chat
-- replies kept arriving on a phone someone else now uses. And the app removes its token at sign-out with
-- its access token, which is refused once that has expired, so a signed-out phone kept the account's pushes.
--
-- user_push_tokens
--   session_id                the sign-in session (refresh-token family) the device registered under.
--                             Signing out of that session (POST /auth/refresh/logout, sent with the
--                             refresh cookie) removes the token without needing a live access token.
--                             NULL on rows from before this release; a mobile sign-out removes the
--                             account's NULL rows instead, and the app re-registers when it next opens.
--   duplicate tokens          one device token, one row: the newest registration of each token stays
--                             (the account that signed in on that phone last), the older rows go. Those
--                             are exactly the rows that push to a phone their account no longer uses.
--   idx_push_token_fcm_token  registering removes the token from every other account, by token.
--
-- Safe alongside the previous image: the column is nullable with no default, so the ALTER rewrites
-- nothing; old code never reads it and its inserts leave it NULL. The delete only removes rows whose
-- token a newer row also holds. Rolling back leaves the column and the index behind, unread.
--
-- Same lock_timeout and to_regclass guard as V77: this table sits on the sign-in path (the app registers
-- right after it signs in), and Flyway runs before Hibernate ddl-auto, so on a fresh database the table
-- does not exist yet and Hibernate creates it, column included, from the entity.
SET LOCAL lock_timeout = '5s';

DO $$
BEGIN
    IF to_regclass('public.user_push_tokens') IS NOT NULL THEN
        ALTER TABLE user_push_tokens
            ADD COLUMN IF NOT EXISTS session_id UUID;

        DELETE FROM user_push_tokens older
        USING user_push_tokens newer
        WHERE older.fcm_token = newer.fcm_token
          AND older.id <> newer.id
          AND (older.updated_at < newer.updated_at
               OR (older.updated_at = newer.updated_at AND older.id < newer.id));

        CREATE INDEX IF NOT EXISTS idx_push_token_fcm_token
            ON user_push_tokens (fcm_token);
    END IF;
END $$;
