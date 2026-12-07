-- Activity history: who changed which order, product, store, staff account or role, and when.
-- Read by GET /api/admin/activity (activity:read) for the dashboard's Activity page and History cards.
--
-- Kept apart from audit_events on purpose: Sentinel's monitor feed reads every audit_events row, and
-- audit metadata is limited to role and permission names. Staff account and role changes are copied
-- here from audit_events (source_audit_id), so the Activity page has one source.
-- Entity: activity/domain/ActivityEvent.

CREATE TABLE IF NOT EXISTS activity_events (
    id              UUID PRIMARY KEY,
    created_at      TIMESTAMPTZ   NOT NULL,
    -- users.id of the staff member; NULL when the server or a scheduled job made the change.
    actor_id        UUID,
    action          VARCHAR(60)   NOT NULL,
    -- ORDER, PRODUCT, STORE, Users (a staff account) or Roles.
    entity_type     VARCHAR(30)   NOT NULL,
    entity_id       VARCHAR(100),
    -- How people knew the item at the time: order number, product title, store name.
    entity_label    VARCHAR(300),
    store_id        UUID,
    -- JSON list of {"field", "from", "to"}. A customer's own details are recorded as the field only.
    changes         TEXT,
    note            VARCHAR(1000),
    outcome         VARCHAR(20)   NOT NULL DEFAULT 'SUCCESS',
    -- The audit_events row a staff account or role change was copied from; NULL for everything else.
    source_audit_id UUID
);

CREATE INDEX IF NOT EXISTS idx_activity_events_entity ON activity_events (entity_type, entity_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_activity_events_created ON activity_events (created_at DESC);
CREATE INDEX IF NOT EXISTS idx_activity_events_actor ON activity_events (actor_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_activity_events_store ON activity_events (store_id, created_at DESC);
CREATE UNIQUE INDEX IF NOT EXISTS uq_activity_events_source_audit ON activity_events (source_audit_id);
