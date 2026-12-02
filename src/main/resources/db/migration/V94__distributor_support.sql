-- Distributor programme, checkpoint 2 part 5: support tickets between distributors and Dithari, their threaded
-- messages (attachments are distributor_programme_files owned by a message) and status history.
-- Entities: distributor/support/**.

CREATE TABLE IF NOT EXISTS distributor_support_tickets (
    id                   UUID PRIMARY KEY,
    number               VARCHAR(30)  NOT NULL,
    company_id           UUID         NOT NULL REFERENCES distributor_companies (id),
    created_by_member_id UUID         NOT NULL REFERENCES distributor_members (id),
    created_by_name      VARCHAR(160) NOT NULL,
    category             VARCHAR(30)  NOT NULL CHECK (category IN ('ORDER', 'PAYMENT', 'SHIPMENT', 'RETURN_RMA',
                             'PRODUCT_TECHNICAL', 'ACCOUNT_AGREEMENT', 'OTHER')),
    priority             VARCHAR(10)  NOT NULL CHECK (priority IN ('LOW', 'NORMAL', 'HIGH', 'URGENT')),
    subject              VARCHAR(120) NOT NULL,
    link_kind            VARCHAR(20) CHECK (link_kind IS NULL OR link_kind IN
                             ('order', 'invoice', 'shipment', 'payment', 'agreement')),
    link_ref             VARCHAR(64),
    status               VARCHAR(20)  NOT NULL CHECK (status IN ('OPEN', 'WAITING_ON_YOU', 'RESOLVED', 'CLOSED')),
    assignee_user_id     UUID,
    assignee_name        VARCHAR(160),
    resolved_at          TIMESTAMPTZ,
    closed_at            TIMESTAMPTZ,
    overdue_notified_for TIMESTAMPTZ,
    version              BIGINT       NOT NULL DEFAULT 0,
    created_at           TIMESTAMPTZ  NOT NULL,
    updated_at           TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_distributor_support_ticket_number UNIQUE (number)
);
CREATE INDEX IF NOT EXISTS idx_distributor_support_tickets_company ON distributor_support_tickets (company_id, updated_at DESC);
CREATE INDEX IF NOT EXISTS idx_distributor_support_tickets_status ON distributor_support_tickets (status, updated_at DESC);

CREATE TABLE IF NOT EXISTS distributor_support_messages (
    id               UUID PRIMARY KEY,
    ticket_id        UUID          NOT NULL REFERENCES distributor_support_tickets (id) ON DELETE CASCADE,
    sender           VARCHAR(12)   NOT NULL CHECK (sender IN ('distributor', 'dithari')),
    author_member_id UUID,
    author_user_id   UUID,
    author_name      VARCHAR(160)  NOT NULL,
    body             VARCHAR(4000) NOT NULL,
    created_at       TIMESTAMPTZ   NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_distributor_support_messages_ticket ON distributor_support_messages (ticket_id, created_at);

CREATE TABLE IF NOT EXISTS distributor_support_events (
    id          UUID PRIMARY KEY,
    ticket_id   UUID         NOT NULL REFERENCES distributor_support_tickets (id) ON DELETE CASCADE,
    status      VARCHAR(20)  NOT NULL,
    occurred_at TIMESTAMPTZ  NOT NULL,
    by_name     VARCHAR(160) NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_distributor_support_events_ticket ON distributor_support_events (ticket_id, occurred_at);
