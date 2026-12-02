-- Distributor programme, checkpoint 2 part 1 (programme and network): the programme's own files and the
-- one-time notices of its reminder jobs. Rebates and marketing funds are paid with credit notes on the account's
-- own ledger (distributor_credit_notes, checkpoint 2 part A; billing/AccountProgrammeCreditNotes).
-- Entities: distributor/programme/**. New tables only; nothing existing is altered.

-- Files distributors (and Dithari staff) attach to programme records: MDF claim proofs, compliance documents,
-- support attachments, the signed agreement and its amendments, and sell-out CSVs. The bytes are in the private
-- object store under distributor-programme/<company_id>/<purpose>/; the type is the one the bytes showed.
-- owner_type/owner_id name the record a file was attached to (once); a file never attached is removed after a day.
CREATE TABLE IF NOT EXISTS distributor_programme_files (
    id                    UUID PRIMARY KEY,
    company_id            UUID         NOT NULL REFERENCES distributor_companies (id),
    purpose               VARCHAR(30)  NOT NULL CHECK (purpose IN
                              ('MDF_PROOF', 'COMPLIANCE_DOCUMENT', 'SUPPORT_ATTACHMENT', 'SELL_OUT_CSV', 'AGREEMENT')),
    object_key            VARCHAR(512) NOT NULL,
    file_name             VARCHAR(200) NOT NULL,
    content_type          VARCHAR(40)  NOT NULL CHECK (content_type IN
                              ('application/pdf', 'image/png', 'image/jpeg', 'text/csv')),
    size_bytes            BIGINT       NOT NULL CHECK (size_bytes > 0 AND size_bytes <= 10485760),
    uploaded_by_member_id UUID REFERENCES distributor_members (id),
    uploaded_by_user_id   UUID,
    owner_type            VARCHAR(30),
    owner_id              UUID,
    created_at            TIMESTAMPTZ  NOT NULL,
    attached_at           TIMESTAMPTZ
);
CREATE INDEX IF NOT EXISTS idx_distributor_programme_files_company ON distributor_programme_files (company_id, created_at);
CREATE INDEX IF NOT EXISTS idx_distributor_programme_files_owner ON distributor_programme_files (owner_type, owner_id);
CREATE INDEX IF NOT EXISTS idx_distributor_programme_files_unattached
    ON distributor_programme_files (created_at) WHERE attached_at IS NULL;

-- Reminders the scheduled jobs sent (lead due soon, sell-out due, document expiry, ...): the unique key makes each
-- one go out once, even with two servers running the same job.
CREATE TABLE IF NOT EXISTS distributor_programme_notices (
    id          UUID PRIMARY KEY,
    company_id  UUID         NOT NULL REFERENCES distributor_companies (id),
    kind        VARCHAR(40)  NOT NULL,
    subject_key VARCHAR(120) NOT NULL,
    sent_at     TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_distributor_programme_notice UNIQUE (company_id, kind, subject_key)
);
