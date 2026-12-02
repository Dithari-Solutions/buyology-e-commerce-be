-- Distributor programme, checkpoint 2 part 4: quarterly purchase targets and their rebate payouts, and the
-- marketing development fund (MDF) requests and claims. Entities: distributor/target/**, distributor/mdf/**.

-- categories_json: {"<ERPNext item group>": amount}. closing_*: Dithari's closing statement for a quarter older
-- than the order history (replaces the count from orders when set).
CREATE TABLE IF NOT EXISTS distributor_quarter_targets (
    id                      UUID PRIMARY KEY,
    company_id              UUID           NOT NULL REFERENCES distributor_companies (id),
    quarter                 VARCHAR(7)     NOT NULL,
    total                   NUMERIC(14, 2) NOT NULL CHECK (total > 0),
    categories_json         TEXT           NOT NULL,
    closing_total           NUMERIC(14, 2) CHECK (closing_total IS NULL OR closing_total >= 0),
    closing_categories_json TEXT,
    updated_by_name         VARCHAR(160)   NOT NULL,
    version                 BIGINT         NOT NULL DEFAULT 0,
    created_at              TIMESTAMPTZ    NOT NULL,
    updated_at              TIMESTAMPTZ    NOT NULL,
    CONSTRAINT uq_distributor_quarter_target UNIQUE (company_id, quarter)
);

-- One payout per company and quarter: the figures at settlement, and the credit note that paid it.
CREATE TABLE IF NOT EXISTS distributor_rebate_payouts (
    id                  UUID PRIMARY KEY,
    company_id          UUID           NOT NULL REFERENCES distributor_companies (id),
    quarter             VARCHAR(7)     NOT NULL,
    purchases           NUMERIC(14, 2) NOT NULL,
    achievement_percent NUMERIC(7, 1)  NOT NULL,
    rate_percent        NUMERIC(5, 2)  NOT NULL,
    amount              NUMERIC(14, 2) NOT NULL CHECK (amount > 0),
    credit_note_number  VARCHAR(30)    NOT NULL,
    paid_at             TIMESTAMPTZ    NOT NULL,
    paid_by_user_id     UUID,
    paid_by_name        VARCHAR(160)   NOT NULL,
    CONSTRAINT uq_distributor_rebate_payout UNIQUE (company_id, quarter)
);

CREATE TABLE IF NOT EXISTS distributor_mdf_requests (
    id                     UUID PRIMARY KEY,
    number                 VARCHAR(30)    NOT NULL,
    company_id             UUID           NOT NULL REFERENCES distributor_companies (id),
    fund_year              INTEGER        NOT NULL,
    created_by_member_id   UUID           NOT NULL REFERENCES distributor_members (id),
    created_by_name        VARCHAR(160)   NOT NULL,
    activity_type          VARCHAR(20)    NOT NULL CHECK (activity_type IN
                               ('EVENT', 'DIGITAL_ADS', 'POS_MATERIAL', 'TRAINING', 'OTHER')),
    title                  VARCHAR(100)   NOT NULL,
    planned_date           DATE           NOT NULL,
    amount                 NUMERIC(14, 2) NOT NULL CHECK (amount > 0),
    description            VARCHAR(2000)  NOT NULL,
    status                 VARCHAR(20)    NOT NULL CHECK (status IN ('DRAFT', 'SUBMITTED', 'PRE_APPROVED', 'DECLINED',
                               'CLAIM_SUBMITTED', 'CLAIM_APPROVED', 'CLAIM_REJECTED')),
    approved_amount        NUMERIC(14, 2) CHECK (approved_amount IS NULL OR approved_amount > 0),
    decision_comment       VARCHAR(1000),
    decided_at             TIMESTAMPTZ,
    claim_submitted_at     TIMESTAMPTZ,
    claim_submitted_by     VARCHAR(160),
    claim_actual_amount    NUMERIC(14, 2) CHECK (claim_actual_amount IS NULL OR claim_actual_amount > 0),
    claim_results          VARCHAR(2000),
    claim_decided_at       TIMESTAMPTZ,
    claim_rejection_reason VARCHAR(1000),
    credit_note_number     VARCHAR(30),
    version                BIGINT         NOT NULL DEFAULT 0,
    created_at             TIMESTAMPTZ    NOT NULL,
    updated_at             TIMESTAMPTZ    NOT NULL,
    CONSTRAINT uq_distributor_mdf_number UNIQUE (number)
);
CREATE INDEX IF NOT EXISTS idx_distributor_mdf_requests_company ON distributor_mdf_requests (company_id, fund_year);
CREATE INDEX IF NOT EXISTS idx_distributor_mdf_requests_status ON distributor_mdf_requests (status);

CREATE TABLE IF NOT EXISTS distributor_mdf_events (
    id          UUID PRIMARY KEY,
    request_id  UUID          NOT NULL REFERENCES distributor_mdf_requests (id) ON DELETE CASCADE,
    status      VARCHAR(20)   NOT NULL,
    occurred_at TIMESTAMPTZ   NOT NULL,
    by_name     VARCHAR(160)  NOT NULL,
    note        VARCHAR(1000)
);
CREATE INDEX IF NOT EXISTS idx_distributor_mdf_events_request ON distributor_mdf_events (request_id, occurred_at);
