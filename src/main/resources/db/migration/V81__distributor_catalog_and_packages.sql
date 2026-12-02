-- Distributor programme, part 2: the local mirror of the ERPNext catalog, the record of each sync run, and
-- the packages Dithari builds for distributors. Entities: distributor/catalog/*, distributor/packages/*.

-- One row per ERPNext Item (item_code). The erp_* columns, name, group, brand, image and description are
-- overwritten by every sync; price_override, hidden and min_order_qty are Dithari's and a sync never
-- touches them.
CREATE TABLE IF NOT EXISTS distributor_catalog_items (
    id                 UUID PRIMARY KEY,
    item_code          VARCHAR(140) NOT NULL,
    name               VARCHAR(255) NOT NULL,
    item_group         VARCHAR(140),
    brand              VARCHAR(140),
    image_url          TEXT,
    description        TEXT,
    stock_uom          VARCHAR(40),
    erp_disabled       BOOLEAN      NOT NULL DEFAULT FALSE,
    erp_price          NUMERIC(14, 2),
    erp_price_currency VARCHAR(3),
    standard_rate      NUMERIC(14, 2),
    erp_stock          INTEGER      NOT NULL DEFAULT 0,
    price_override     NUMERIC(14, 2) CHECK (price_override IS NULL OR price_override > 0),
    hidden             BOOLEAN      NOT NULL DEFAULT FALSE,
    min_order_qty      INTEGER      NOT NULL DEFAULT 1 CHECK (min_order_qty >= 1),
    removed_from_erp   BOOLEAN      NOT NULL DEFAULT FALSE,
    last_seen_at       TIMESTAMPTZ,
    synced_at          TIMESTAMPTZ,
    created_at         TIMESTAMPTZ  NOT NULL,
    updated_at         TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_distributor_catalog_item_code UNIQUE (item_code)
);
CREATE INDEX IF NOT EXISTS idx_distributor_catalog_listed
    ON distributor_catalog_items (hidden, erp_disabled, removed_from_erp);

-- Sync runs. At most one RUNNING row: the partial unique index is the lock that keeps both backend
-- servers from syncing at the same time (the loser's insert does nothing).
CREATE TABLE IF NOT EXISTS distributor_catalog_syncs (
    id            UUID PRIMARY KEY,
    trigger_type  VARCHAR(20)  NOT NULL CHECK (trigger_type IN ('SCHEDULED', 'MANUAL')),
    status        VARCHAR(20)  NOT NULL CHECK (status IN ('RUNNING', 'SUCCEEDED', 'FAILED')),
    started_at    TIMESTAMPTZ  NOT NULL,
    finished_at   TIMESTAMPTZ,
    items_seen    INTEGER      NOT NULL DEFAULT 0,
    items_created INTEGER      NOT NULL DEFAULT 0,
    items_updated INTEGER      NOT NULL DEFAULT 0,
    items_removed INTEGER      NOT NULL DEFAULT 0,
    error         VARCHAR(1000),
    triggered_by  UUID
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_distributor_catalog_sync_running
    ON distributor_catalog_syncs (status) WHERE status = 'RUNNING';
CREATE INDEX IF NOT EXISTS idx_distributor_catalog_sync_started ON distributor_catalog_syncs (started_at DESC);

CREATE TABLE IF NOT EXISTS distributor_packages (
    id                  UUID PRIMARY KEY,
    code                VARCHAR(40)    NOT NULL,
    name                VARCHAR(160)   NOT NULL,
    description         TEXT,
    image_key           TEXT,
    image_url           TEXT,
    price               NUMERIC(14, 2) NOT NULL CHECK (price > 0),
    currency            VARCHAR(3)     NOT NULL DEFAULT 'USD',
    status              VARCHAR(20)    NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'PUBLISHED', 'ARCHIVED')),
    available_from      TIMESTAMPTZ,
    available_until     TIMESTAMPTZ,
    max_per_distributor INTEGER CHECK (max_per_distributor IS NULL OR max_per_distributor >= 1),
    featured            BOOLEAN        NOT NULL DEFAULT FALSE,
    warranty_months     INTEGER CHECK (warranty_months IS NULL OR warranty_months BETWEEN 0 AND 120),
    created_by          UUID,
    created_at          TIMESTAMPTZ    NOT NULL,
    updated_at          TIMESTAMPTZ    NOT NULL,
    CONSTRAINT chk_distributor_package_window
        CHECK (available_from IS NULL OR available_until IS NULL OR available_until > available_from)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_distributor_packages_code ON distributor_packages (UPPER(code));
CREATE INDEX IF NOT EXISTS idx_distributor_packages_status ON distributor_packages (status);

CREATE TABLE IF NOT EXISTS distributor_package_lines (
    id         UUID PRIMARY KEY,
    package_id UUID         NOT NULL REFERENCES distributor_packages (id) ON DELETE CASCADE,
    item_code  VARCHAR(140) NOT NULL,
    quantity   INTEGER      NOT NULL CHECK (quantity >= 1),
    position   INTEGER      NOT NULL DEFAULT 0,
    CONSTRAINT uq_distributor_package_line UNIQUE (package_id, item_code)
);
CREATE INDEX IF NOT EXISTS idx_distributor_package_lines_item ON distributor_package_lines (item_code);

-- Who may buy a package. Both lists empty = every distributor.
CREATE TABLE IF NOT EXISTS distributor_package_companies (
    package_id UUID NOT NULL REFERENCES distributor_packages (id) ON DELETE CASCADE,
    company_id UUID NOT NULL REFERENCES distributor_companies (id) ON DELETE CASCADE,
    PRIMARY KEY (package_id, company_id)
);

CREATE TABLE IF NOT EXISTS distributor_package_countries (
    package_id   UUID       NOT NULL REFERENCES distributor_packages (id) ON DELETE CASCADE,
    country_code VARCHAR(3) NOT NULL,
    PRIMARY KEY (package_id, country_code)
);
