-- Distributor programme, checkpoint 2 part 2: the distributor's own reseller network (price levels, resellers,
-- their notes and history) and the leads Dithari passes on. Entities: distributor/reseller/**, distributor/lead/**.

-- The company's discount off its list price for each of its three reseller price levels. No row = the default.
CREATE TABLE IF NOT EXISTS distributor_reseller_price_levels (
    id               UUID PRIMARY KEY,
    company_id       UUID          NOT NULL REFERENCES distributor_companies (id),
    level            VARCHAR(10)   NOT NULL CHECK (level IN ('LEVEL_1', 'LEVEL_2', 'LEVEL_3')),
    discount_percent NUMERIC(5, 2) NOT NULL CHECK (discount_percent >= 0 AND discount_percent <= 90),
    updated_at       TIMESTAMPTZ   NOT NULL,
    updated_by_name  VARCHAR(160),
    CONSTRAINT uq_distributor_reseller_price_level UNIQUE (company_id, level)
);

-- Contacts and addresses are small lists always read and replaced with the reseller, kept as JSON text.
CREATE TABLE IF NOT EXISTS distributor_resellers (
    id                  UUID PRIMARY KEY,
    company_id          UUID         NOT NULL REFERENCES distributor_companies (id),
    company_name        VARCHAR(120) NOT NULL,
    city                VARCHAR(60)  NOT NULL,
    country             VARCHAR(2)   NOT NULL,
    status              VARCHAR(20)  NOT NULL CHECK (status IN ('INVITED', 'ACTIVE', 'SUSPENDED')),
    price_level         VARCHAR(10)  NOT NULL CHECK (price_level IN ('LEVEL_1', 'LEVEL_2', 'LEVEL_3')),
    account_manager_id  UUID         NOT NULL REFERENCES distributor_members (id),
    contacts_json       TEXT         NOT NULL,
    addresses_json      TEXT         NOT NULL,
    invite_email        VARCHAR(160),
    invite_sent_at      TIMESTAMPTZ,
    invite_last_sent_at TIMESTAMPTZ,
    invite_send_count   INTEGER      NOT NULL DEFAULT 0,
    joined_at           TIMESTAMPTZ,
    suspended_at        TIMESTAMPTZ,
    suspended_by        VARCHAR(160),
    suspension_reason   VARCHAR(500),
    lead_number         VARCHAR(20),
    version             BIGINT       NOT NULL DEFAULT 0,
    created_at          TIMESTAMPTZ  NOT NULL,
    updated_at          TIMESTAMPTZ  NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_distributor_resellers_name ON distributor_resellers (company_id, LOWER(company_name));
CREATE INDEX IF NOT EXISTS idx_distributor_resellers_company ON distributor_resellers (company_id, created_at);

CREATE TABLE IF NOT EXISTS distributor_reseller_notes (
    id               UUID PRIMARY KEY,
    reseller_id      UUID          NOT NULL REFERENCES distributor_resellers (id) ON DELETE CASCADE,
    author_member_id UUID,
    author_name      VARCHAR(160)  NOT NULL,
    body             VARCHAR(2000) NOT NULL,
    created_at       TIMESTAMPTZ   NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_distributor_reseller_notes_reseller ON distributor_reseller_notes (reseller_id, created_at);

CREATE TABLE IF NOT EXISTS distributor_reseller_events (
    id          UUID PRIMARY KEY,
    reseller_id UUID         NOT NULL REFERENCES distributor_resellers (id) ON DELETE CASCADE,
    kind        VARCHAR(30)  NOT NULL CHECK (kind IN ('invited', 'invite_resent', 'joined', 'level_changed', 'suspended',
                    'reactivated', 'converted_from_lead')),
    occurred_at TIMESTAMPTZ  NOT NULL,
    by_name     VARCHAR(160) NOT NULL,
    reason      VARCHAR(500),
    from_level  VARCHAR(10),
    to_level    VARCHAR(10),
    lead_number VARCHAR(20)
);
CREATE INDEX IF NOT EXISTS idx_distributor_reseller_events_reseller ON distributor_reseller_events (reseller_id, occurred_at);

-- Lead numbers LD-10001, LD-10002, ...: their own counter, as the dashboard shows them.
CREATE SEQUENCE IF NOT EXISTS distributor_lead_seq START WITH 10001;

-- A lead belongs to the distributor it is assigned to now (company_id). Notes and events carry the company they
-- were written under, so a distributor never sees what another distributor wrote before a reassignment.
CREATE TABLE IF NOT EXISTS distributor_leads (
    id                  UUID PRIMARY KEY,
    number              VARCHAR(20)   NOT NULL,
    company_id          UUID          NOT NULL REFERENCES distributor_companies (id),
    kind                VARCHAR(30)   NOT NULL CHECK (kind IN ('RESELLER_APPLICATION', 'CUSTOMER_ENQUIRY')),
    source              VARCHAR(20)   NOT NULL CHECK (source IN ('WEBSITE', 'DITHARI_SALES', 'TRADE_SHOW', 'REFERRAL')),
    lead_company        VARCHAR(120)  NOT NULL,
    contact_name        VARCHAR(80)   NOT NULL,
    email               VARCHAR(160)  NOT NULL,
    phone               VARCHAR(40)   NOT NULL,
    city                VARCHAR(60)   NOT NULL,
    country             VARCHAR(2)    NOT NULL,
    interest_categories TEXT          NOT NULL,
    interest_units      INTEGER       NOT NULL CHECK (interest_units > 0),
    interest_frequency  VARCHAR(10)   NOT NULL CHECK (interest_frequency IN ('MONTHLY', 'ONE_OFF')),
    message             VARCHAR(2000) NOT NULL,
    status              VARCHAR(20)   NOT NULL CHECK (status IN
                            ('NEW', 'ACCEPTED', 'DECLINED', 'CONTACTED', 'QUALIFIED', 'CONVERTED', 'LOST')),
    assigned_at         TIMESTAMPTZ   NOT NULL,
    respond_by          TIMESTAMPTZ   NOT NULL,
    responded_at        TIMESTAMPTZ,
    decline_reason      VARCHAR(20),
    lost_reason         VARCHAR(20),
    reason_detail       VARCHAR(500),
    reseller_id         UUID REFERENCES distributor_resellers (id) ON DELETE SET NULL,
    reminder_sent_at    TIMESTAMPTZ,
    overdue_notified_at TIMESTAMPTZ,
    created_by_user_id  UUID,
    version             BIGINT        NOT NULL DEFAULT 0,
    created_at          TIMESTAMPTZ   NOT NULL,
    updated_at          TIMESTAMPTZ   NOT NULL,
    CONSTRAINT uq_distributor_lead_number UNIQUE (number)
);
CREATE INDEX IF NOT EXISTS idx_distributor_leads_company ON distributor_leads (company_id, assigned_at DESC);
CREATE INDEX IF NOT EXISTS idx_distributor_leads_open ON distributor_leads (respond_by) WHERE status = 'NEW';

CREATE TABLE IF NOT EXISTS distributor_lead_events (
    id          UUID PRIMARY KEY,
    lead_id     UUID         NOT NULL REFERENCES distributor_leads (id) ON DELETE CASCADE,
    company_id  UUID         NOT NULL REFERENCES distributor_companies (id),
    kind        VARCHAR(20)  NOT NULL CHECK (kind IN ('assigned', 'accepted', 'declined', 'contacted', 'qualified',
                    'converted', 'lost')),
    occurred_at TIMESTAMPTZ  NOT NULL,
    by_name     VARCHAR(160) NOT NULL,
    reason      VARCHAR(20),
    detail      VARCHAR(500),
    late        BOOLEAN      NOT NULL DEFAULT FALSE
);
CREATE INDEX IF NOT EXISTS idx_distributor_lead_events_lead ON distributor_lead_events (lead_id, occurred_at);

CREATE TABLE IF NOT EXISTS distributor_lead_notes (
    id               UUID PRIMARY KEY,
    lead_id          UUID          NOT NULL REFERENCES distributor_leads (id) ON DELETE CASCADE,
    company_id       UUID          NOT NULL REFERENCES distributor_companies (id),
    author_member_id UUID,
    author_name      VARCHAR(160)  NOT NULL,
    body             VARCHAR(2000) NOT NULL,
    created_at       TIMESTAMPTZ   NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_distributor_lead_notes_lead ON distributor_lead_notes (lead_id, created_at);
