-- Optimistic-lock version for carts, the net under the row lock every cart write now takes.
--
-- carts.total_price is a sum recalculated by read-then-write, and two parallel edits used to leave it
-- wrong: see CartRowLock. The lock is what serialises them; this column is what turns a writer that
-- forgets the lock into a conflict instead of a silently wrong total.
--
-- Safe for the previous image, which runs beside the new one during a deploy and comes back on a
-- failed one: it does not know the column, and its INSERTs take the DEFAULT. Its UPDATEs leave the
-- number alone, so a write of its own is not seen as a conflict by the new image.
--
-- Metadata only: since Postgres 11 a constant DEFAULT rewrites nothing. It still needs a moment of
-- ACCESS EXCLUSIVE, and waiting in that queue behind a long transaction would hold up every cart
-- request queued behind it, so it gives up instead. A failed migration fails the deploy, which rolls
-- back cleanly and can simply be retried.
--
-- Same to_regclass guard as V42/V61/V62: Flyway runs BEFORE Hibernate ddl-auto, so on a fresh database
-- this is a safe no-op and Hibernate creates the column from the entity.
SET LOCAL lock_timeout = '5s';

DO $$
BEGIN
    IF to_regclass('public.carts') IS NOT NULL THEN
        ALTER TABLE carts ADD COLUMN IF NOT EXISTS version BIGINT NOT NULL DEFAULT 0;
    END IF;
END $$;
