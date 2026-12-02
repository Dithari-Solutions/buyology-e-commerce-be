-- Distributor programme, part 4: payments. Uploaded proof files, bank transfers with their invoice
-- allocations and timeline, Stripe PaymentIntents and the Stripe webhook idempotency ledger.
-- Entities: distributor/payment/domain/*.

-- Proof files. The bytes are in the private object store under distributor-proofs/<company_id>/; this
-- row holds the key, the type the bytes showed and a cleaned display name.
CREATE TABLE IF NOT EXISTS distributor_files (
    id                    UUID PRIMARY KEY,
    company_id            UUID         NOT NULL REFERENCES distributor_companies (id),
    purpose               VARCHAR(30)  NOT NULL CHECK (purpose IN ('BANK_TRANSFER_PROOF')),
    object_key            VARCHAR(512) NOT NULL,
    file_name             VARCHAR(200) NOT NULL,
    content_type          VARCHAR(40)  NOT NULL CHECK (content_type IN ('application/pdf', 'image/png', 'image/jpeg')),
    size_bytes            BIGINT       NOT NULL CHECK (size_bytes > 0 AND size_bytes <= 10485760),
    uploaded_by_member_id UUID         NOT NULL REFERENCES distributor_members (id),
    transfer_id           UUID,
    created_at            TIMESTAMPTZ  NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_distributor_files_company ON distributor_files (company_id);
CREATE INDEX IF NOT EXISTS idx_distributor_files_transfer ON distributor_files (transfer_id);

CREATE TABLE IF NOT EXISTS distributor_bank_transfers (
    id                        UUID PRIMARY KEY,
    number                    VARCHAR(30)    NOT NULL,
    company_id                UUID           NOT NULL REFERENCES distributor_companies (id),
    payment_reference         VARCHAR(40)    NOT NULL,
    amount_due                NUMERIC(14, 2) NOT NULL,
    amount_sent               NUMERIC(14, 2) NOT NULL CHECK (amount_sent > 0),
    currency                  VARCHAR(3)     NOT NULL,
    transfer_date             DATE           NOT NULL,
    sender_bank               VARCHAR(120)   NOT NULL,
    account_holder            VARCHAR(120)   NOT NULL,
    bank_reference            VARCHAR(40)    NOT NULL,
    bank_reference_normalized VARCHAR(40)    NOT NULL,
    note                      VARCHAR(500),
    status                    VARCHAR(20)    NOT NULL CHECK (status IN
                                  ('SUBMITTED', 'UNDER_REVIEW', 'APPROVED', 'REJECTED', 'WITHDRAWN')),
    submitted_at              TIMESTAMPTZ    NOT NULL,
    submitted_by_member_id    UUID           NOT NULL REFERENCES distributor_members (id),
    submitted_by_name         VARCHAR(160)   NOT NULL,
    review_started_at         TIMESTAMPTZ,
    decided_at                TIMESTAMPTZ,
    decided_by                UUID,
    decided_by_name           VARCHAR(160),
    amount_received           NUMERIC(14, 2) CHECK (amount_received IS NULL OR amount_received > 0),
    unapplied                 NUMERIC(14, 2) CHECK (unapplied IS NULL OR unapplied >= 0),
    rejection_reason          VARCHAR(30) CHECK (rejection_reason IS NULL OR rejection_reason IN
                                  ('PROOF_UNREADABLE', 'AMOUNT_MISMATCH', 'FUNDS_NOT_RECEIVED', 'WRONG_REFERENCE', 'OTHER')),
    rejection_note            VARCHAR(500),
    receipt_number            VARCHAR(30),
    resubmission_of           UUID REFERENCES distributor_bank_transfers (id),
    resubmitted_as            UUID REFERENCES distributor_bank_transfers (id),
    duplicate_of              UUID REFERENCES distributor_bank_transfers (id),
    amount_flag               VARCHAR(10) CHECK (amount_flag IS NULL OR amount_flag IN ('UNDER', 'OVER')),
    version                   BIGINT         NOT NULL DEFAULT 0,
    created_at                TIMESTAMPTZ    NOT NULL,
    updated_at                TIMESTAMPTZ    NOT NULL,
    CONSTRAINT uq_distributor_bank_transfer_number UNIQUE (number)
);
CREATE INDEX IF NOT EXISTS idx_distributor_transfers_company ON distributor_bank_transfers (company_id, submitted_at DESC);
CREATE INDEX IF NOT EXISTS idx_distributor_transfers_status ON distributor_bank_transfers (status);
CREATE INDEX IF NOT EXISTS idx_distributor_transfers_reference
    ON distributor_bank_transfers (company_id, bank_reference_normalized);

CREATE TABLE IF NOT EXISTS distributor_bank_transfer_allocations (
    id            UUID PRIMARY KEY,
    transfer_id   UUID           NOT NULL REFERENCES distributor_bank_transfers (id) ON DELETE CASCADE,
    invoice_id    UUID           NOT NULL REFERENCES distributor_invoices (id),
    amount_due    NUMERIC(14, 2) NOT NULL,
    applied       NUMERIC(14, 2),
    balance_after NUMERIC(14, 2),
    CONSTRAINT uq_distributor_transfer_allocation UNIQUE (transfer_id, invoice_id)
);
CREATE INDEX IF NOT EXISTS idx_distributor_transfer_alloc_invoice ON distributor_bank_transfer_allocations (invoice_id);

CREATE TABLE IF NOT EXISTS distributor_bank_transfer_events (
    id          UUID PRIMARY KEY,
    transfer_id UUID         NOT NULL REFERENCES distributor_bank_transfers (id) ON DELETE CASCADE,
    type        VARCHAR(20)  NOT NULL CHECK (type IN
                    ('submitted', 'under_review', 'approved', 'rejected', 'withdrawn', 'resubmitted')),
    occurred_at TIMESTAMPTZ  NOT NULL,
    by_name     VARCHAR(160) NOT NULL,
    actor_id    UUID
);
CREATE INDEX IF NOT EXISTS idx_distributor_transfer_events_transfer
    ON distributor_bank_transfer_events (transfer_id, occurred_at);

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_distributor_files_transfer') THEN
        ALTER TABLE distributor_files ADD CONSTRAINT fk_distributor_files_transfer
            FOREIGN KEY (transfer_id) REFERENCES distributor_bank_transfers (id);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_distributor_invoice_payment_transfer') THEN
        ALTER TABLE distributor_invoice_payments ADD CONSTRAINT fk_distributor_invoice_payment_transfer
            FOREIGN KEY (transfer_id) REFERENCES distributor_bank_transfers (id);
    END IF;
END $$;

-- Stripe PaymentIntents. The client secret is never stored. status is Stripe's own value.
CREATE TABLE IF NOT EXISTS distributor_payment_intents (
    id                       UUID PRIMARY KEY,
    company_id               UUID           NOT NULL REFERENCES distributor_companies (id),
    stripe_payment_intent_id VARCHAR(80),
    purpose                  VARCHAR(20)    NOT NULL CHECK (purpose IN ('ORDER', 'INVOICES')),
    order_id                 UUID REFERENCES distributor_orders (id),
    amount                   NUMERIC(14, 2) NOT NULL CHECK (amount > 0),
    amount_minor             BIGINT         NOT NULL CHECK (amount_minor > 0),
    currency                 VARCHAR(3)     NOT NULL,
    status                   VARCHAR(40)    NOT NULL,
    created_by_member_id     UUID           NOT NULL REFERENCES distributor_members (id),
    created_by_name          VARCHAR(160)   NOT NULL,
    card_brand               VARCHAR(30),
    card_last4               VARCHAR(4),
    failure_code             VARCHAR(80),
    succeeded_at             TIMESTAMPTZ,
    recorded_at              TIMESTAMPTZ,
    unapplied                NUMERIC(14, 2) CHECK (unapplied IS NULL OR unapplied >= 0),
    version                  BIGINT         NOT NULL DEFAULT 0,
    created_at               TIMESTAMPTZ    NOT NULL,
    updated_at               TIMESTAMPTZ    NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_distributor_payment_intent_stripe
    ON distributor_payment_intents (stripe_payment_intent_id) WHERE stripe_payment_intent_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_distributor_payment_intents_company ON distributor_payment_intents (company_id, created_at DESC);

CREATE TABLE IF NOT EXISTS distributor_payment_intent_invoices (
    intent_id  UUID NOT NULL REFERENCES distributor_payment_intents (id) ON DELETE CASCADE,
    invoice_id UUID NOT NULL REFERENCES distributor_invoices (id),
    PRIMARY KEY (intent_id, invoice_id)
);
CREATE INDEX IF NOT EXISTS idx_distributor_intent_invoices_invoice ON distributor_payment_intent_invoices (invoice_id);

-- One row per Stripe event id: the claim insert does nothing on a replay.
CREATE TABLE IF NOT EXISTS distributor_stripe_events (
    id                UUID PRIMARY KEY,
    event_id          VARCHAR(80) NOT NULL,
    event_type        VARCHAR(80) NOT NULL,
    payment_intent_id VARCHAR(80),
    outcome           VARCHAR(40),
    received_at       TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_distributor_stripe_event UNIQUE (event_id)
);
