-- Distributor programme, checkpoint 2 part 6: each distributor's agreement with Dithari (terms, amendments,
-- renewal and amendment requests raised as support tickets) and its compliance documents with their review
-- history. Entities: distributor/agreement/**, distributor/compliance/**.

-- One agreement per company. territory/exclusivity/brands/categories/contacts are small JSON values always read
-- and replaced together with the agreement.
CREATE TABLE IF NOT EXISTS distributor_agreements (
    id                  UUID PRIMARY KEY,
    company_id          UUID           NOT NULL REFERENCES distributor_companies (id),
    number              VARCHAR(40)    NOT NULL,
    signed_at           TIMESTAMPTZ,
    signed_file_id      UUID REFERENCES distributor_programme_files (id),
    territory_json      TEXT           NOT NULL,
    exclusivity_json    TEXT           NOT NULL,
    brands_json         TEXT           NOT NULL,
    categories_json     TEXT           NOT NULL,
    start_date          DATE           NOT NULL,
    end_date            DATE           NOT NULL,
    renewal_term_months INTEGER        NOT NULL CHECK (renewal_term_months BETWEEN 0 AND 120),
    notice_days         INTEGER        NOT NULL CHECK (notice_days BETWEEN 0 AND 365),
    annual_commitment   NUMERIC(14, 2) NOT NULL CHECK (annual_commitment >= 0),
    payment_terms_note  VARCHAR(500),
    contacts_json       TEXT           NOT NULL,
    updated_by_name     VARCHAR(160)   NOT NULL,
    version             BIGINT         NOT NULL DEFAULT 0,
    created_at          TIMESTAMPTZ    NOT NULL,
    updated_at          TIMESTAMPTZ    NOT NULL,
    CONSTRAINT uq_distributor_agreement_company UNIQUE (company_id)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_distributor_agreement_number ON distributor_agreements (UPPER(number));

CREATE TABLE IF NOT EXISTS distributor_agreement_amendments (
    id             UUID PRIMARY KEY,
    agreement_id   UUID          NOT NULL REFERENCES distributor_agreements (id) ON DELETE CASCADE,
    code           VARCHAR(10)   NOT NULL,
    effective_date DATE          NOT NULL,
    title          VARCHAR(120)  NOT NULL,
    summary        VARCHAR(2000) NOT NULL,
    file_id        UUID REFERENCES distributor_programme_files (id),
    created_at     TIMESTAMPTZ   NOT NULL,
    CONSTRAINT uq_distributor_agreement_amendment UNIQUE (agreement_id, code)
);

CREATE TABLE IF NOT EXISTS distributor_agreement_requests (
    id            UUID PRIMARY KEY,
    agreement_id  UUID         NOT NULL REFERENCES distributor_agreements (id) ON DELETE CASCADE,
    ticket_id     UUID         NOT NULL REFERENCES distributor_support_tickets (id),
    ticket_number VARCHAR(30)  NOT NULL,
    kind          VARCHAR(20)  NOT NULL CHECK (kind IN ('renewal', 'amendment')),
    requested_at  TIMESTAMPTZ  NOT NULL,
    by_name       VARCHAR(160) NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_distributor_agreement_requests ON distributor_agreement_requests (agreement_id, requested_at);

-- One row per company and kind once something was uploaded (a kind with no row is "missing"). previous_* keep
-- the approved copy on file while a replacement is reviewed. reminded_for = "<state>:<expires_on>" of the last
-- expiry reminder, so each one goes out once.
CREATE TABLE IF NOT EXISTS distributor_compliance_documents (
    id                   UUID PRIMARY KEY,
    company_id           UUID          NOT NULL REFERENCES distributor_companies (id),
    kind                 VARCHAR(30)   NOT NULL CHECK (kind IN ('TRADE_LICENCE', 'VAT_CERTIFICATE', 'INSURANCE_CERTIFICATE',
                             'SIGNATORY_ID', 'BANK_LETTER', 'CODE_OF_CONDUCT')),
    status               VARCHAR(20)   NOT NULL CHECK (status IN ('UNDER_REVIEW', 'APPROVED', 'REJECTED')),
    file_id              UUID          NOT NULL REFERENCES distributor_programme_files (id),
    expires_on           DATE          NOT NULL,
    uploaded_at          TIMESTAMPTZ   NOT NULL,
    uploaded_by          VARCHAR(160)  NOT NULL,
    reviewed_at          TIMESTAMPTZ,
    reviewed_by_user_id  UUID,
    reason               VARCHAR(1000),
    previous_file_id     UUID REFERENCES distributor_programme_files (id),
    previous_expires_on  DATE,
    previous_approved_at TIMESTAMPTZ,
    reminded_for         VARCHAR(40),
    version              BIGINT        NOT NULL DEFAULT 0,
    created_at           TIMESTAMPTZ   NOT NULL,
    updated_at           TIMESTAMPTZ   NOT NULL,
    CONSTRAINT uq_distributor_compliance_document UNIQUE (company_id, kind)
);
CREATE INDEX IF NOT EXISTS idx_distributor_compliance_documents_status ON distributor_compliance_documents (status);

CREATE TABLE IF NOT EXISTS distributor_compliance_document_events (
    id          UUID PRIMARY KEY,
    document_id UUID          NOT NULL REFERENCES distributor_compliance_documents (id) ON DELETE CASCADE,
    status      VARCHAR(20)   NOT NULL,
    occurred_at TIMESTAMPTZ   NOT NULL,
    by_name     VARCHAR(160)  NOT NULL,
    note        VARCHAR(1000)
);
CREATE INDEX IF NOT EXISTS idx_distributor_compliance_document_events
    ON distributor_compliance_document_events (document_id, occurred_at);
