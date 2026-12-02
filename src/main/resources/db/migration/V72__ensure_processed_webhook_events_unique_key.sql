-- The webhook ledger stops a repeat delivery with its unique event_key, but the table came from
-- Hibernate, so no migration ever guaranteed that key on an existing database. The ledger's claim is
-- now INSERT ... ON CONFLICT DO NOTHING, which skips a repeat only if the key is really there.
--
-- Normally the constraint exists and this does nothing and locks nothing. If it is missing the index
-- is built here: the table holds one short row per event, so that takes moments once it has the table.
-- Getting there means waiting for open writers, with every later webhook queued behind that wait, so it
-- gives up after 5s, which fails the deploy cleanly and can simply be retried. If duplicates exist
-- the index cannot be built, and failing would stop the deploy, so it says so and leaves the table
-- alone; the terminal-status check still stops a repeat settling a payment twice. The previous image
-- is unaffected either way: it inserts the same rows, and a repeat already failed for it.
--
-- Guarded with to_regclass because Flyway runs BEFORE Hibernate ddl-auto: on a fresh database the
-- table does not exist yet and Hibernate creates it, with the constraint, from the entity.
SET LOCAL lock_timeout = '5s';

DO $$
BEGIN
    IF to_regclass('public.processed_webhook_events') IS NULL THEN
        RETURN;
    END IF;

    IF EXISTS (
        SELECT 1
        FROM pg_index i
        JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = i.indkey[0]
        WHERE i.indrelid = 'public.processed_webhook_events'::regclass
          AND i.indisunique
          AND i.indisvalid
          AND i.indnatts = 1
          AND a.attname = 'event_key'
    ) THEN
        RETURN;
    END IF;

    IF EXISTS (SELECT 1 FROM processed_webhook_events GROUP BY event_key HAVING count(*) > 1) THEN
        RAISE WARNING 'processed_webhook_events has duplicate event_key rows and no unique key; review them by hand';
        RETURN;
    END IF;

    CREATE UNIQUE INDEX IF NOT EXISTS uq_processed_webhook_event_key ON processed_webhook_events (event_key);
END $$;
