-- Distributor programme, checkpoint 2 part 3: monthly sell-out and inventory reports. One row per company and
-- period (YYYY-MM, Dubai months). lines = the figures last submitted; draft_json = the saved work in progress as
-- typed or imported (it may still have mistakes, so it is kept as raw text). Entities: distributor/sellout/**.

CREATE TABLE IF NOT EXISTS distributor_sell_out_reports (
    id                 UUID PRIMARY KEY,
    company_id         UUID         NOT NULL REFERENCES distributor_companies (id),
    period             VARCHAR(7)   NOT NULL,
    status             VARCHAR(20)  NOT NULL CHECK (status IN ('DRAFT', 'SUBMITTED', 'ACCEPTED', 'NEEDS_CORRECTION')),
    draft_json         TEXT,
    upload_file_id     UUID REFERENCES distributor_programme_files (id),
    first_submitted_at TIMESTAMPTZ,
    submitted_at       TIMESTAMPTZ,
    submitted_by       VARCHAR(160),
    decided_at         TIMESTAMPTZ,
    decided_by_user_id UUID,
    correction_comment VARCHAR(1000),
    updated_by         VARCHAR(160) NOT NULL,
    version            BIGINT       NOT NULL DEFAULT 0,
    created_at         TIMESTAMPTZ  NOT NULL,
    updated_at         TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_distributor_sell_out_period UNIQUE (company_id, period)
);
CREATE INDEX IF NOT EXISTS idx_distributor_sell_out_status ON distributor_sell_out_reports (status, period);

-- A reseller named on a submitted line cannot be deleted (no cascade): the distributor suspends it instead.
CREATE TABLE IF NOT EXISTS distributor_sell_out_lines (
    id            UUID PRIMARY KEY,
    report_id     UUID         NOT NULL REFERENCES distributor_sell_out_reports (id) ON DELETE CASCADE,
    position      INTEGER      NOT NULL,
    sku           VARCHAR(140) NOT NULL,
    units_sold    INTEGER      NOT NULL CHECK (units_sold >= 0),
    units_on_hand INTEGER      NOT NULL CHECK (units_on_hand >= 0),
    reseller_id   UUID REFERENCES distributor_resellers (id)
);
CREATE INDEX IF NOT EXISTS idx_distributor_sell_out_lines_report ON distributor_sell_out_lines (report_id, position);
CREATE INDEX IF NOT EXISTS idx_distributor_sell_out_lines_reseller ON distributor_sell_out_lines (reseller_id);

CREATE TABLE IF NOT EXISTS distributor_sell_out_events (
    id          UUID PRIMARY KEY,
    report_id   UUID          NOT NULL REFERENCES distributor_sell_out_reports (id) ON DELETE CASCADE,
    kind        VARCHAR(30)   NOT NULL CHECK (kind IN ('submitted', 'resubmitted', 'accepted', 'correction_requested')),
    occurred_at TIMESTAMPTZ   NOT NULL,
    by_name     VARCHAR(160)  NOT NULL,
    comment     VARCHAR(1000)
);
CREATE INDEX IF NOT EXISTS idx_distributor_sell_out_events_report ON distributor_sell_out_events (report_id, occurred_at);
