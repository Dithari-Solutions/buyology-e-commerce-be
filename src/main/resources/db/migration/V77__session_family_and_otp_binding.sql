-- Columns behind the sign-in hardening: which session a refresh token belongs to and why it was
-- revoked, which client a signup code was issued to, and the last authenticator time step spent.
--
-- refresh_tokens
--   family_id          every token rotated out of one sign-in. Lets a replay, a logout or a reset end
--                      the whole session rather than the one row it happened to present.
--   session_started_at when that sign-in happened, so rotation cannot renew a session forever.
--   revoke_reason      only ROTATED earns the reuse grace. A token revoked by logout, password reset
--                      or an admin used to look identical to one that had just been rotated.
--   token_version      the login's token_version (V78) when the token was issued. A reset's bulk revoke
--                      cannot see a token a rotation in flight has yet to write, so this ends it instead.
--   idx_refresh_tokens_family
--                      a logout or a replay ends a session by family_id. The entity declares this, but
--                      production runs ddl validate, which creates nothing. Partial because every row's
--                      family_id is NULL at this point, so it starts empty: one pass over the table,
--                      under the lock the ALTER already holds, and no sort.
-- email_otp
--   client_nonce_hash  hash of the HttpOnly cookie handed to the client that started the signup.
-- mfa_credentials
--   last_used_step     the TOTP time step last accepted, so a code cannot be used twice.
--
-- Safe alongside the previous image: every column is nullable with no default, so each ALTER is a
-- catalogue change that rewrites nothing, old code never reads them, and its inserts leave them NULL.
-- Null is meaningful to the new code too: it marks a row written before this release, which keeps the
-- behaviour it had. Rolling back leaves the columns behind, unread.
--
-- lock_timeout: the ALTERs are instant once they hold the table, but waiting for that lock queues
-- every later query on it, and these tables sit on the sign-in path. Better that the migration fails
-- and the deploy rolls back than that sign-ins stall behind it.
--
-- Same to_regclass guard as V52: Flyway runs before Hibernate ddl-auto, so on a fresh database these
-- tables do not exist yet and Hibernate creates the columns from the entities.
SET LOCAL lock_timeout = '5s';

DO $$
BEGIN
    IF to_regclass('public.mfa_credentials') IS NOT NULL THEN
        ALTER TABLE mfa_credentials
            ADD COLUMN IF NOT EXISTS last_used_step BIGINT;
    END IF;
    IF to_regclass('public.email_otp') IS NOT NULL THEN
        ALTER TABLE email_otp
            ADD COLUMN IF NOT EXISTS client_nonce_hash VARCHAR(64);
    END IF;
    IF to_regclass('public.refresh_tokens') IS NOT NULL THEN
        ALTER TABLE refresh_tokens
            ADD COLUMN IF NOT EXISTS family_id UUID,
            ADD COLUMN IF NOT EXISTS session_started_at TIMESTAMPTZ,
            ADD COLUMN IF NOT EXISTS revoke_reason VARCHAR(20),
            ADD COLUMN IF NOT EXISTS token_version INTEGER;
        CREATE INDEX IF NOT EXISTS idx_refresh_tokens_family
            ON refresh_tokens (family_id) WHERE family_id IS NOT NULL;
    END IF;
END $$;
