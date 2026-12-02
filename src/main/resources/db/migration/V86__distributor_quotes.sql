-- Distributor commerce, part 3: quote requests (RFQ). The distributor asks for prices on items and packages,
-- Dithari offers (prices, valid until, terms) or declines, the distributor counter-offers, declines or accepts;
-- accepting places the order at the offered prices. Entities: distributor/quote/*.

CREATE TABLE IF NOT EXISTS distributor_quotes (
    id                     UUID PRIMARY KEY,
    number                 VARCHAR(30)  NOT NULL,
    company_id             UUID         NOT NULL REFERENCES distributor_companies (id),
    requested_by_member_id UUID         NOT NULL REFERENCES distributor_members (id),
    requested_by_name      VARCHAR(160) NOT NULL,
    status                 VARCHAR(12)  NOT NULL CHECK (status IN
                               ('REQUESTED', 'OFFERED', 'COUNTERED', 'CONVERTED', 'DECLINED')),
    needed_by              DATE,
    notes                  VARCHAR(1000),
    valid_until            DATE,
    terms                  VARCHAR(1000),
    decline_reason         VARCHAR(500),
    currency               VARCHAR(3)   NOT NULL,
    order_id               UUID REFERENCES distributor_orders (id),
    version                BIGINT       NOT NULL DEFAULT 0,
    created_at             TIMESTAMPTZ  NOT NULL,
    updated_at             TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_distributor_quote_number UNIQUE (number)
);
CREATE INDEX IF NOT EXISTS idx_distributor_quotes_company ON distributor_quotes (company_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_distributor_quotes_status ON distributor_quotes (status);

CREATE TABLE IF NOT EXISTS distributor_quote_items (
    id                 UUID PRIMARY KEY,
    quote_id           UUID           NOT NULL REFERENCES distributor_quotes (id) ON DELETE CASCADE,
    position           INTEGER        NOT NULL,
    kind               VARCHAR(10)    NOT NULL CHECK (kind IN ('PRODUCT', 'PACKAGE')),
    item_id            UUID           NOT NULL,
    sku                VARCHAR(140)   NOT NULL,
    name               VARCHAR(255)   NOT NULL,
    image_url          TEXT,
    quantity           INTEGER        NOT NULL CHECK (quantity >= 1),
    your_unit_price    NUMERIC(14, 2) NOT NULL CHECK (your_unit_price >= 0),
    target_unit_price  NUMERIC(14, 2) CHECK (target_unit_price IS NULL OR target_unit_price >= 0),
    offered_unit_price NUMERIC(14, 2) CHECK (offered_unit_price IS NULL OR offered_unit_price > 0),
    counter_unit_price NUMERIC(14, 2) CHECK (counter_unit_price IS NULL OR counter_unit_price > 0)
);
CREATE INDEX IF NOT EXISTS idx_distributor_quote_items_quote ON distributor_quote_items (quote_id);

CREATE TABLE IF NOT EXISTS distributor_quote_messages (
    id          UUID PRIMARY KEY,
    quote_id    UUID         NOT NULL REFERENCES distributor_quotes (id) ON DELETE CASCADE,
    side        VARCHAR(12)  NOT NULL CHECK (side IN ('DISTRIBUTOR', 'DITHARI')),
    author_name VARCHAR(160) NOT NULL,
    author_id   UUID,
    kind        VARCHAR(10)  NOT NULL CHECK (kind IN ('REQUEST', 'OFFER', 'COUNTER', 'MESSAGE', 'STATUS')),
    body        VARCHAR(2000),
    status      VARCHAR(12),
    created_at  TIMESTAMPTZ  NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_distributor_quote_messages_quote ON distributor_quote_messages (quote_id, created_at);

-- The order an accepted quote became, and its lines.
ALTER TABLE distributor_orders ADD COLUMN IF NOT EXISTS quote_id UUID;
ALTER TABLE distributor_order_lines ADD COLUMN IF NOT EXISTS quote_id UUID;
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_distributor_order_quote') THEN
        ALTER TABLE distributor_orders ADD CONSTRAINT fk_distributor_order_quote
            FOREIGN KEY (quote_id) REFERENCES distributor_quotes (id);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_distributor_order_line_quote') THEN
        ALTER TABLE distributor_order_lines ADD CONSTRAINT fk_distributor_order_line_quote
            FOREIGN KEY (quote_id) REFERENCES distributor_quotes (id);
    END IF;
END $$;
