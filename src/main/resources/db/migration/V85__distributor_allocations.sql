-- Distributor commerce, part 2: allocations. Units of one catalog item Dithari reserves for one distributor at
-- an agreed price until a day; the distributor orders them (cap = what is left) or releases them, and they end
-- after reserved_until (Dubai day). While active, the units left on an allocation are held out of the general
-- catalog stock for everyone. Entities: distributor/allocation/*.

CREATE TABLE IF NOT EXISTS distributor_allocations (
    id              UUID PRIMARY KEY,
    number          VARCHAR(30)    NOT NULL,
    company_id      UUID           NOT NULL REFERENCES distributor_companies (id),
    catalog_item_id UUID           NOT NULL REFERENCES distributor_catalog_items (id),
    item_code       VARCHAR(140)   NOT NULL,
    name            VARCHAR(255)   NOT NULL,
    image_url       TEXT,
    brand           VARCHAR(140),
    category        VARCHAR(140),
    allocated_units INTEGER        NOT NULL CHECK (allocated_units >= 1),
    ordered_units   INTEGER        NOT NULL DEFAULT 0 CHECK (ordered_units >= 0),
    released_units  INTEGER        NOT NULL DEFAULT 0 CHECK (released_units >= 0),
    unit_price      NUMERIC(14, 2) NOT NULL CHECK (unit_price > 0),
    list_unit_price NUMERIC(14, 2) NOT NULL CHECK (list_unit_price >= 0),
    currency        VARCHAR(3)     NOT NULL,
    reserved_until  DATE           NOT NULL,
    status          VARCHAR(10)    NOT NULL CHECK (status IN ('ACTIVE', 'EXPIRED')),
    note            VARCHAR(500),
    ended_at        TIMESTAMPTZ,
    created_by      UUID,
    version         BIGINT         NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ    NOT NULL,
    updated_at      TIMESTAMPTZ    NOT NULL,
    CONSTRAINT uq_distributor_allocation_number UNIQUE (number),
    CONSTRAINT chk_distributor_allocation_units CHECK (ordered_units + released_units <= allocated_units)
);
CREATE INDEX IF NOT EXISTS idx_distributor_allocations_company ON distributor_allocations (company_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_distributor_allocations_active ON distributor_allocations (item_code) WHERE status = 'ACTIVE';

CREATE TABLE IF NOT EXISTS distributor_allocation_events (
    id            UUID PRIMARY KEY,
    allocation_id UUID         NOT NULL REFERENCES distributor_allocations (id) ON DELETE CASCADE,
    type          VARCHAR(20)  NOT NULL CHECK (type IN
                      ('ALLOCATED', 'ORDERED', 'RELEASED', 'EXTENDED', 'EXPIRED', 'ORDER_CANCELLED')),
    units         INTEGER      NOT NULL CHECK (units >= 0),
    order_id      UUID,
    order_number  VARCHAR(30),
    by_name       VARCHAR(160) NOT NULL,
    note          VARCHAR(500),
    occurred_at   TIMESTAMPTZ  NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_distributor_allocation_events ON distributor_allocation_events (allocation_id, occurred_at);

-- An order line drawn from an allocation (priced at its agreed price, its units taken from the reservation).
ALTER TABLE distributor_order_lines ADD COLUMN IF NOT EXISTS allocation_id UUID;
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_distributor_order_line_allocation') THEN
        ALTER TABLE distributor_order_lines ADD CONSTRAINT fk_distributor_order_line_allocation
            FOREIGN KEY (allocation_id) REFERENCES distributor_allocations (id);
    END IF;
END $$;
CREATE INDEX IF NOT EXISTS idx_distributor_order_lines_allocation ON distributor_order_lines (allocation_id)
    WHERE allocation_id IS NOT NULL;
