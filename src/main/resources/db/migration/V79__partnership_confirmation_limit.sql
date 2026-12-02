-- One confirmation email per address per 24 hours (BIZ-01). The public partner form accepts any
-- address, so without a limit a script could make Buyology mail one inbox without end. The address is
-- kept only as a SHA-256 of its lower-cased form, which is enough to count and reveals nothing new:
-- the full address is already in the payload.
ALTER TABLE partnership_requests ADD COLUMN contact_email_hash VARCHAR(64);
ALTER TABLE partnership_requests ADD COLUMN email_sent_at TIMESTAMPTZ;
CREATE INDEX idx_partnership_email_hash_sent ON partnership_requests (contact_email_hash, email_sent_at)
    WHERE email_sent_at IS NOT NULL;

-- A skipped repeat confirmation is recorded as SKIPPED. The V63 check constraint was created unnamed,
-- so it is found by what it checks rather than by a guessed name.
DO $$
DECLARE c record;
BEGIN
    FOR c IN SELECT conname FROM pg_constraint
             WHERE conrelid = 'partnership_requests'::regclass AND contype = 'c'
               AND pg_get_constraintdef(oid) LIKE '%email_status%'
    LOOP
        EXECUTE format('ALTER TABLE partnership_requests DROP CONSTRAINT %I', c.conname);
    END LOOP;
END $$;
ALTER TABLE partnership_requests ADD CONSTRAINT partnership_requests_email_status_check
    CHECK (email_status IN ('PENDING','SENT','FAILED','SKIPPED'));
