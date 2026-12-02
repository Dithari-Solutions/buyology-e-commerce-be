-- Distributor programme, part 3: orders (lines, units per item, status history, shipments), approval
-- requests, invoices and the payments applied to them, and the units delivered into each region store
-- listing. Entities: distributor/order/domain/*, distributor/billing/*, distributor/store/*.

-- One counter for every document number (DO-, INV-, BT-, APR-, RCPT-), shared by both servers.
CREATE SEQUENCE IF NOT EXISTS distributor_document_seq START WITH 1 INCREMENT BY 1;

CREATE TABLE IF NOT EXISTS distributor_approval_requests (
    id                     UUID PRIMARY KEY,
    number                 VARCHAR(30)    NOT NULL,
    company_id             UUID           NOT NULL REFERENCES distributor_companies (id),
    requested_by_member_id UUID           NOT NULL REFERENCES distributor_members (id),
    requested_by_name      VARCHAR(160)   NOT NULL,
    status                 VARCHAR(20)    NOT NULL CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED')),
    approval_limit         NUMERIC(14, 2) NOT NULL,
    draft_json             TEXT           NOT NULL,
    quote_json             TEXT           NOT NULL,
    total                  NUMERIC(14, 2) NOT NULL,
    currency               VARCHAR(3)     NOT NULL,
    decided_at             TIMESTAMPTZ,
    decided_by_member_id   UUID REFERENCES distributor_members (id),
    decided_by_name        VARCHAR(160),
    rejection_reason       VARCHAR(500),
    order_id               UUID,
    version                BIGINT         NOT NULL DEFAULT 0,
    created_at             TIMESTAMPTZ    NOT NULL,
    updated_at             TIMESTAMPTZ    NOT NULL,
    CONSTRAINT uq_distributor_approval_number UNIQUE (number)
);
CREATE INDEX IF NOT EXISTS idx_distributor_approvals_company ON distributor_approval_requests (company_id, created_at DESC);

CREATE TABLE IF NOT EXISTS distributor_orders (
    id                      UUID PRIMARY KEY,
    number                  VARCHAR(30)    NOT NULL,
    company_id              UUID           NOT NULL REFERENCES distributor_companies (id),
    placed_by_member_id     UUID           NOT NULL REFERENCES distributor_members (id),
    placed_by_name          VARCHAR(160)   NOT NULL,
    status                  VARCHAR(20)    NOT NULL CHECK (status IN
                                ('AWAITING_PAYMENT', 'PLACED', 'PROCESSING', 'SHIPPED', 'DELIVERED', 'CANCELLED')),
    payment_method          VARCHAR(20)    NOT NULL CHECK (payment_method IN ('CARD', 'BANK_TRANSFER', 'ACCOUNT')),
    purchase_order          VARCHAR(40)    NOT NULL,
    notes                   VARCHAR(500),
    incoterm                VARCHAR(3)     NOT NULL CHECK (incoterm IN ('EXW', 'FCA', 'DAP', 'DDP')),
    delivery_option         VARCHAR(20)    NOT NULL CHECK (delivery_option IN ('STANDARD', 'EXPRESS', 'FREIGHT', 'PICKUP')),
    ship_to_warehouse_id    UUID REFERENCES distributor_warehouses (id),
    ship_to_name            VARCHAR(80),
    ship_to_code            VARCHAR(16),
    ship_to_contact_name    VARCHAR(80),
    ship_to_contact_phone   VARCHAR(20),
    ship_to_receiving_hours VARCHAR(80),
    ship_line1              VARCHAR(120),
    ship_line2              VARCHAR(120),
    ship_city               VARCHAR(80),
    ship_region             VARCHAR(80),
    ship_postal_code        VARCHAR(20),
    ship_country            VARCHAR(80),
    customer_company_name   VARCHAR(200)   NOT NULL,
    customer_contact_name   VARCHAR(160),
    customer_email          VARCHAR(255),
    customer_phone          VARCHAR(40),
    customer_tax_id         VARCHAR(80),
    bill_line1              VARCHAR(120),
    bill_line2              VARCHAR(120),
    bill_city               VARCHAR(80),
    bill_region             VARCHAR(80),
    bill_postal_code        VARCHAR(20),
    bill_country            VARCHAR(80),
    requested_delivery_date DATE,
    allow_partial_shipments BOOLEAN        NOT NULL DEFAULT FALSE,
    currency                VARCHAR(3)     NOT NULL,
    subtotal                NUMERIC(14, 2) NOT NULL CHECK (subtotal >= 0),
    shipping                NUMERIC(14, 2) NOT NULL CHECK (shipping >= 0),
    vat_rate                NUMERIC(5, 2)  NOT NULL CHECK (vat_rate >= 0),
    vat                     NUMERIC(14, 2) NOT NULL CHECK (vat >= 0),
    total                   NUMERIC(14, 2) NOT NULL CHECK (total >= 0),
    approval_request_id     UUID REFERENCES distributor_approval_requests (id),
    approved_by_member_id   UUID REFERENCES distributor_members (id),
    approved_by_name        VARCHAR(160),
    approved_at             TIMESTAMPTZ,
    cancel_reason           VARCHAR(500),
    cancelled_at            TIMESTAMPTZ,
    placed_at               TIMESTAMPTZ,
    processing_at           TIMESTAMPTZ,
    shipped_at              TIMESTAMPTZ,
    delivered_at            TIMESTAMPTZ,
    stock_pushed_at         TIMESTAMPTZ,
    stock_push_error        VARCHAR(1000),
    erp_sales_order         VARCHAR(140),
    erp_synced_at           TIMESTAMPTZ,
    erp_sync_error          VARCHAR(1000),
    version                 BIGINT         NOT NULL DEFAULT 0,
    created_at              TIMESTAMPTZ    NOT NULL,
    updated_at              TIMESTAMPTZ    NOT NULL,
    CONSTRAINT uq_distributor_order_number UNIQUE (number)
);
CREATE INDEX IF NOT EXISTS idx_distributor_orders_company ON distributor_orders (company_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_distributor_orders_status ON distributor_orders (status);
CREATE INDEX IF NOT EXISTS idx_distributor_orders_warehouse ON distributor_orders (ship_to_warehouse_id);

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_distributor_approval_order') THEN
        ALTER TABLE distributor_approval_requests ADD CONSTRAINT fk_distributor_approval_order
            FOREIGN KEY (order_id) REFERENCES distributor_orders (id);
    END IF;
END $$;

CREATE TABLE IF NOT EXISTS distributor_order_lines (
    id              UUID PRIMARY KEY,
    order_id        UUID           NOT NULL REFERENCES distributor_orders (id) ON DELETE CASCADE,
    position        INTEGER        NOT NULL,
    kind            VARCHAR(10)    NOT NULL CHECK (kind IN ('PRODUCT', 'PACKAGE')),
    catalog_item_id UUID REFERENCES distributor_catalog_items (id),
    package_id      UUID REFERENCES distributor_packages (id),
    sku             VARCHAR(140)   NOT NULL,
    name            VARCHAR(255)   NOT NULL,
    image_url       TEXT,
    brand           VARCHAR(140),
    category        VARCHAR(140),
    units_per_item  INTEGER        NOT NULL DEFAULT 1 CHECK (units_per_item >= 1),
    quantity        INTEGER        NOT NULL CHECK (quantity >= 1),
    list_unit_price NUMERIC(14, 2) NOT NULL,
    unit_price      NUMERIC(14, 2) NOT NULL CHECK (unit_price >= 0),
    line_total      NUMERIC(14, 2) NOT NULL CHECK (line_total >= 0),
    contents_json   TEXT,
    CONSTRAINT chk_distributor_order_line_ref CHECK (
        (kind = 'PRODUCT' AND catalog_item_id IS NOT NULL) OR (kind = 'PACKAGE' AND package_id IS NOT NULL))
);
CREATE INDEX IF NOT EXISTS idx_distributor_order_lines_order ON distributor_order_lines (order_id);
CREATE INDEX IF NOT EXISTS idx_distributor_order_lines_package ON distributor_order_lines (package_id);

-- Units per ERPNext item code with packages opened up: what the reservation counts and the delivery pushes.
CREATE TABLE IF NOT EXISTS distributor_order_units (
    id        UUID PRIMARY KEY,
    order_id  UUID           NOT NULL REFERENCES distributor_orders (id) ON DELETE CASCADE,
    item_code VARCHAR(140)   NOT NULL,
    item_name VARCHAR(255)   NOT NULL,
    units     INTEGER        NOT NULL CHECK (units >= 1),
    rate      NUMERIC(14, 2) NOT NULL CHECK (rate >= 0),
    CONSTRAINT uq_distributor_order_unit UNIQUE (order_id, item_code)
);
CREATE INDEX IF NOT EXISTS idx_distributor_order_units_item ON distributor_order_units (item_code);

CREATE TABLE IF NOT EXISTS distributor_order_events (
    id          UUID PRIMARY KEY,
    order_id    UUID        NOT NULL REFERENCES distributor_orders (id) ON DELETE CASCADE,
    status      VARCHAR(20) NOT NULL CHECK (status IN
                    ('AWAITING_PAYMENT', 'PLACED', 'PROCESSING', 'SHIPPED', 'DELIVERED', 'CANCELLED')),
    occurred_at TIMESTAMPTZ NOT NULL,
    actor_id    UUID,
    note        VARCHAR(500)
);
CREATE INDEX IF NOT EXISTS idx_distributor_order_events_order ON distributor_order_events (order_id, occurred_at);

CREATE TABLE IF NOT EXISTS distributor_shipments (
    id              UUID PRIMARY KEY,
    order_id        UUID        NOT NULL REFERENCES distributor_orders (id) ON DELETE CASCADE,
    carrier         VARCHAR(80) NOT NULL,
    tracking_number VARCHAR(80) NOT NULL,
    mode            VARCHAR(10) NOT NULL DEFAULT 'PARCEL' CHECK (mode IN ('PARCEL', 'FREIGHT')),
    parcel_count    INTEGER     NOT NULL DEFAULT 1 CHECK (parcel_count >= 1),
    weight_kg       NUMERIC(10, 2) CHECK (weight_kg IS NULL OR weight_kg >= 0),
    eta             TIMESTAMPTZ,
    shipped_at      TIMESTAMPTZ NOT NULL,
    delivered_at    TIMESTAMPTZ,
    received_by     VARCHAR(120),
    proof_reference VARCHAR(120),
    created_at      TIMESTAMPTZ NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_distributor_shipments_order ON distributor_shipments (order_id);

-- One invoice per order. amount_paid only grows; balance = total - amount_paid while OPEN.
CREATE TABLE IF NOT EXISTS distributor_invoices (
    id             UUID PRIMARY KEY,
    number         VARCHAR(30)    NOT NULL,
    company_id     UUID           NOT NULL REFERENCES distributor_companies (id),
    order_id       UUID           NOT NULL REFERENCES distributor_orders (id),
    issued_at      TIMESTAMPTZ    NOT NULL,
    due_at         TIMESTAMPTZ    NOT NULL,
    payment_method VARCHAR(20)    NOT NULL CHECK (payment_method IN ('CARD', 'BANK_TRANSFER', 'ACCOUNT')),
    currency       VARCHAR(3)     NOT NULL,
    subtotal       NUMERIC(14, 2) NOT NULL,
    shipping       NUMERIC(14, 2) NOT NULL,
    vat_rate       NUMERIC(5, 2)  NOT NULL,
    vat            NUMERIC(14, 2) NOT NULL,
    total          NUMERIC(14, 2) NOT NULL CHECK (total >= 0),
    amount_paid    NUMERIC(14, 2) NOT NULL DEFAULT 0 CHECK (amount_paid >= 0),
    status         VARCHAR(10)    NOT NULL CHECK (status IN ('OPEN', 'PAID', 'VOID')),
    paid_at        TIMESTAMPTZ,
    voided_at      TIMESTAMPTZ,
    version        BIGINT         NOT NULL DEFAULT 0,
    created_at     TIMESTAMPTZ    NOT NULL,
    updated_at     TIMESTAMPTZ    NOT NULL,
    CONSTRAINT uq_distributor_invoice_number UNIQUE (number),
    CONSTRAINT uq_distributor_invoice_order UNIQUE (order_id)
);
CREATE INDEX IF NOT EXISTS idx_distributor_invoices_company ON distributor_invoices (company_id, status, due_at);

-- Money applied to an invoice. A transfer or a PaymentIntent pays an invoice at most once (the partial
-- unique indexes), which is what makes recording a payment safe to repeat. transfer_id gets its foreign
-- key in V83, where distributor_bank_transfers is created.
CREATE TABLE IF NOT EXISTS distributor_invoice_payments (
    id                       UUID PRIMARY KEY,
    invoice_id               UUID           NOT NULL REFERENCES distributor_invoices (id),
    company_id               UUID           NOT NULL REFERENCES distributor_companies (id),
    paid_at                  TIMESTAMPTZ    NOT NULL,
    amount                   NUMERIC(14, 2) NOT NULL CHECK (amount > 0),
    method                   VARCHAR(20)    NOT NULL CHECK (method IN ('CARD', 'BANK_TRANSFER')),
    reference                VARCHAR(140)   NOT NULL,
    card_brand               VARCHAR(30),
    card_last4               VARCHAR(4),
    transfer_id              UUID,
    stripe_payment_intent_id VARCHAR(80),
    created_at               TIMESTAMPTZ    NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_distributor_invoice_payments_invoice ON distributor_invoice_payments (invoice_id);
CREATE UNIQUE INDEX IF NOT EXISTS uq_distributor_invoice_payment_transfer
    ON distributor_invoice_payments (invoice_id, transfer_id) WHERE transfer_id IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS uq_distributor_invoice_payment_intent
    ON distributor_invoice_payments (invoice_id, stripe_payment_intent_id) WHERE stripe_payment_intent_id IS NOT NULL;

-- Units each distributor received into a region store listing (store_products row), one row per listing.
CREATE TABLE IF NOT EXISTS distributor_store_stock (
    id                UUID PRIMARY KEY,
    company_id        UUID         NOT NULL REFERENCES distributor_companies (id),
    store_id          UUID         NOT NULL,
    store_product_id  UUID         NOT NULL,
    product_id        UUID         NOT NULL,
    item_code         VARCHAR(140) NOT NULL,
    name              VARCHAR(255) NOT NULL,
    image_url         TEXT,
    units_received    INTEGER      NOT NULL DEFAULT 0 CHECK (units_received >= 0),
    first_received_at TIMESTAMPTZ,
    last_received_at  TIMESTAMPTZ,
    created_at        TIMESTAMPTZ  NOT NULL,
    updated_at        TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_distributor_store_stock_listing UNIQUE (store_product_id)
);
CREATE INDEX IF NOT EXISTS idx_distributor_store_stock_company ON distributor_store_stock (company_id);

DO $$
BEGIN
    IF to_regclass('public.stores') IS NOT NULL
       AND NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_distributor_store_stock_store') THEN
        ALTER TABLE distributor_store_stock ADD CONSTRAINT fk_distributor_store_stock_store
            FOREIGN KEY (store_id) REFERENCES stores (id);
    END IF;
    IF to_regclass('public.store_products') IS NOT NULL
       AND NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_distributor_store_stock_listing') THEN
        ALTER TABLE distributor_store_stock ADD CONSTRAINT fk_distributor_store_stock_listing
            FOREIGN KEY (store_product_id) REFERENCES store_products (id);
    END IF;
    IF to_regclass('public.products') IS NOT NULL
       AND NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_distributor_store_stock_product') THEN
        ALTER TABLE distributor_store_stock ADD CONSTRAINT fk_distributor_store_stock_product
            FOREIGN KEY (product_id) REFERENCES products (id);
    END IF;
END $$;
