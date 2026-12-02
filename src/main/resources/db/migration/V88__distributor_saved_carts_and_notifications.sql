-- Distributor commerce, part 5: saved carts (per member) and the in-app notification feed with each member's
-- email choices. Entities: distributor/savedcart/*, distributor/notification/*.

CREATE TABLE IF NOT EXISTS distributor_saved_carts (
    id              UUID PRIMARY KEY,
    company_id      UUID         NOT NULL REFERENCES distributor_companies (id),
    member_id       UUID         NOT NULL REFERENCES distributor_members (id),
    created_by_name VARCHAR(160) NOT NULL,
    name            VARCHAR(80)  NOT NULL,
    lines_json      TEXT         NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL,
    updated_at      TIMESTAMPTZ  NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_distributor_saved_carts_member ON distributor_saved_carts (member_id, updated_at DESC);

CREATE TABLE IF NOT EXISTS distributor_notifications (
    id          UUID PRIMARY KEY,
    company_id  UUID         NOT NULL REFERENCES distributor_companies (id),
    member_id   UUID         NOT NULL REFERENCES distributor_members (id),
    event       VARCHAR(40)  NOT NULL,
    params_json TEXT         NOT NULL,
    href        VARCHAR(300) NOT NULL,
    read_at     TIMESTAMPTZ,
    created_at  TIMESTAMPTZ  NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_distributor_notifications_member ON distributor_notifications (member_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_distributor_notifications_unread ON distributor_notifications (member_id)
    WHERE read_at IS NULL;
CREATE INDEX IF NOT EXISTS idx_distributor_notifications_created ON distributor_notifications (created_at);

-- Only saved choices have a row; an event without one keeps its email (the default is on).
CREATE TABLE IF NOT EXISTS distributor_notification_prefs (
    id         UUID PRIMARY KEY,
    member_id  UUID        NOT NULL REFERENCES distributor_members (id),
    event      VARCHAR(40) NOT NULL,
    email      BOOLEAN     NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_distributor_notification_pref UNIQUE (member_id, event)
);
