-- Distributor commerce, part 4: returns (RMA) on delivered order lines, their proof photos, and the credit notes
-- of the distributor's account (a return settled, money received beyond what the invoices owed; the programme's
-- rebates and MDF claims use the same ledger once merged). Applying a credit note to an invoice is an invoice
-- payment with method CREDIT_NOTE. Entities: distributor/returns/*, distributor/billing/DistributorCreditNote*.

CREATE TABLE IF NOT EXISTS distributor_returns (
    id                   UUID PRIMARY KEY,
    number               VARCHAR(30)    NOT NULL,
    company_id           UUID           NOT NULL REFERENCES distributor_companies (id),
    order_id             UUID           NOT NULL REFERENCES distributor_orders (id),
    order_line_id        UUID           NOT NULL REFERENCES distributor_order_lines (id),
    line_key             VARCHAR(80)    NOT NULL,
    product_name         VARCHAR(255)   NOT NULL,
    sku                  VARCHAR(140)   NOT NULL,
    quantity             INTEGER        NOT NULL CHECK (quantity >= 1),
    unit_price           NUMERIC(14, 2) NOT NULL CHECK (unit_price >= 0),
    serials_json         TEXT           NOT NULL,
    reason               VARCHAR(30)    NOT NULL CHECK (reason IN
                             ('DEAD_ON_ARRIVAL', 'DEFECTIVE', 'DAMAGED_IN_TRANSIT', 'WRONG_ITEM')),
    description          VARCHAR(2000)  NOT NULL,
    resolution           VARCHAR(20)    NOT NULL CHECK (resolution IN ('REPAIR', 'REPLACE', 'REFUND', 'CREDIT_NOTE')),
    status               VARCHAR(12)    NOT NULL CHECK (status IN
                             ('REQUESTED', 'APPROVED', 'RECEIVED', 'RESOLVED', 'REJECTED')),
    outcome              VARCHAR(10) CHECK (outcome IS NULL OR outcome IN ('REPLACED', 'CREDITED')),
    rejection_reason     VARCHAR(500),
    credit_note_id       UUID,
    created_by_member_id UUID           NOT NULL REFERENCES distributor_members (id),
    created_by_name      VARCHAR(160)   NOT NULL,
    version              BIGINT         NOT NULL DEFAULT 0,
    created_at           TIMESTAMPTZ    NOT NULL,
    updated_at           TIMESTAMPTZ    NOT NULL,
    CONSTRAINT uq_distributor_return_number UNIQUE (number)
);
CREATE INDEX IF NOT EXISTS idx_distributor_returns_company ON distributor_returns (company_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_distributor_returns_line ON distributor_returns (order_line_id);

CREATE TABLE IF NOT EXISTS distributor_return_events (
    id          UUID PRIMARY KEY,
    return_id   UUID        NOT NULL REFERENCES distributor_returns (id) ON DELETE CASCADE,
    status      VARCHAR(12) NOT NULL CHECK (status IN ('REQUESTED', 'APPROVED', 'RECEIVED', 'RESOLVED', 'REJECTED')),
    outcome     VARCHAR(10),
    note        VARCHAR(500),
    actor_id    UUID,
    occurred_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_distributor_return_events_return ON distributor_return_events (return_id, occurred_at);

-- Proof photos. The bytes are in the private object store under distributor-proofs/<company_id>/returns/.
CREATE TABLE IF NOT EXISTS distributor_return_photos (
    id                    UUID PRIMARY KEY,
    company_id            UUID         NOT NULL REFERENCES distributor_companies (id),
    return_id             UUID REFERENCES distributor_returns (id),
    object_key            VARCHAR(512) NOT NULL,
    file_name             VARCHAR(200) NOT NULL,
    content_type          VARCHAR(40)  NOT NULL CHECK (content_type IN ('application/pdf', 'image/png', 'image/jpeg')),
    size_bytes            BIGINT       NOT NULL CHECK (size_bytes > 0 AND size_bytes <= 10485760),
    uploaded_by_member_id UUID         NOT NULL REFERENCES distributor_members (id),
    created_at            TIMESTAMPTZ  NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_distributor_return_photos_return ON distributor_return_photos (return_id);
CREATE INDEX IF NOT EXISTS idx_distributor_return_photos_company ON distributor_return_photos (company_id);

-- The account's credit notes. One note per source record (source + source_ref), which is what makes issuing one
-- safe to repeat: a retried settlement or webhook finds the note it already issued.
CREATE TABLE IF NOT EXISTS distributor_credit_notes (
    id                UUID PRIMARY KEY,
    number            VARCHAR(30)    NOT NULL,
    company_id        UUID           NOT NULL REFERENCES distributor_companies (id),
    source            VARCHAR(20)    NOT NULL CHECK (source IN ('RETURN', 'OVERPAYMENT', 'REBATE', 'MDF')),
    source_ref        VARCHAR(80)    NOT NULL,
    amount            NUMERIC(14, 2) NOT NULL CHECK (amount > 0),
    applied           NUMERIC(14, 2) NOT NULL DEFAULT 0 CHECK (applied >= 0),
    currency          VARCHAR(3)     NOT NULL,
    order_id          UUID REFERENCES distributor_orders (id),
    return_id         UUID REFERENCES distributor_returns (id),
    transfer_id       UUID REFERENCES distributor_bank_transfers (id),
    payment_intent_id UUID REFERENCES distributor_payment_intents (id),
    memo              VARCHAR(500),
    issued_at         TIMESTAMPTZ    NOT NULL,
    issued_by_user_id UUID,
    issued_by_name    VARCHAR(160)   NOT NULL,
    version           BIGINT         NOT NULL DEFAULT 0,
    created_at        TIMESTAMPTZ    NOT NULL,
    updated_at        TIMESTAMPTZ    NOT NULL,
    CONSTRAINT uq_distributor_credit_note_number UNIQUE (number),
    CONSTRAINT uq_distributor_credit_note_source UNIQUE (source, source_ref),
    CONSTRAINT chk_distributor_credit_note_applied CHECK (applied <= amount)
);
CREATE INDEX IF NOT EXISTS idx_distributor_credit_notes_company ON distributor_credit_notes (company_id, issued_at DESC);

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_distributor_return_credit_note') THEN
        ALTER TABLE distributor_returns ADD CONSTRAINT fk_distributor_return_credit_note
            FOREIGN KEY (credit_note_id) REFERENCES distributor_credit_notes (id);
    END IF;
END $$;

-- A credit note applied to an invoice is a payment on it: method CREDIT_NOTE, at most once per note and invoice.
ALTER TABLE distributor_invoice_payments ADD COLUMN IF NOT EXISTS credit_note_id UUID;
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_distributor_invoice_payment_credit_note') THEN
        ALTER TABLE distributor_invoice_payments ADD CONSTRAINT fk_distributor_invoice_payment_credit_note
            FOREIGN KEY (credit_note_id) REFERENCES distributor_credit_notes (id);
    END IF;
END $$;
ALTER TABLE distributor_invoice_payments DROP CONSTRAINT IF EXISTS distributor_invoice_payments_method_check;
ALTER TABLE distributor_invoice_payments ADD CONSTRAINT distributor_invoice_payments_method_check
    CHECK (method IN ('CARD', 'BANK_TRANSFER', 'CREDIT_NOTE'));
CREATE UNIQUE INDEX IF NOT EXISTS uq_distributor_invoice_payment_credit_note
    ON distributor_invoice_payments (invoice_id, credit_note_id) WHERE credit_note_id IS NOT NULL;
