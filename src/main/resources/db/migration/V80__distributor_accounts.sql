-- Distributor programme, part 1: the distributor companies, their team members and invites, and their
-- ship-to warehouses. Entities: distributor/company/domain/*, distributor/warehouse/DistributorWarehouse.
--
-- New tables, created unguarded like V63 and V69: nothing in them has to exist first. Foreign keys to
-- tables Hibernate created (countries, stores, users) are added in the guarded block at the end, because
-- on a brand-new database Flyway runs before Hibernate has created those tables.

CREATE TABLE IF NOT EXISTS distributor_companies (
    id                   UUID PRIMARY KEY,
    name                 VARCHAR(200) NOT NULL,
    status               VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'SUSPENDED')),
    country_id           UUID         NOT NULL,
    store_id             UUID,
    trade_license_number VARCHAR(80),
    trade_license_expiry DATE,
    tax_id               VARCHAR(80),
    contact_name         VARCHAR(160) NOT NULL,
    contact_email        VARCHAR(255) NOT NULL,
    contact_phone        VARCHAR(40),
    address_line1        VARCHAR(120),
    address_line2        VARCHAR(120),
    address_city         VARCHAR(80),
    address_region       VARCHAR(80),
    address_postal_code  VARCHAR(20),
    address_country      VARCHAR(80),
    credit_limit         NUMERIC(14, 2) NOT NULL DEFAULT 0 CHECK (credit_limit >= 0),
    payment_term_days    INTEGER      NOT NULL DEFAULT 30 CHECK (payment_term_days BETWEEN 0 AND 180),
    currency             VARCHAR(3)   NOT NULL DEFAULT 'USD',
    erp_customer         VARCHAR(140),
    created_by           UUID,
    created_at           TIMESTAMPTZ  NOT NULL,
    updated_at           TIMESTAMPTZ  NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_distributor_companies_name ON distributor_companies (LOWER(name));
CREATE INDEX IF NOT EXISTS idx_distributor_companies_country ON distributor_companies (country_id);
CREATE INDEX IF NOT EXISTS idx_distributor_companies_store ON distributor_companies (store_id);

-- One membership per login (user_id), and one per email address across every company.
CREATE TABLE IF NOT EXISTS distributor_members (
    id                  UUID PRIMARY KEY,
    company_id          UUID         NOT NULL REFERENCES distributor_companies (id),
    user_id             UUID         NOT NULL,
    email               VARCHAR(255) NOT NULL,
    name                VARCHAR(160) NOT NULL,
    role                VARCHAR(20)  NOT NULL CHECK (role IN ('OWNER', 'BUYER', 'FINANCE', 'LOGISTICS')),
    status              VARCHAR(20)  NOT NULL CHECK (status IN ('INVITED', 'ACTIVE', 'DISABLED')),
    approval_limit      NUMERIC(14, 2) CHECK (approval_limit IS NULL OR approval_limit >= 0),
    invited_by          UUID,
    invited_at          TIMESTAMPTZ,
    last_invite_sent_at TIMESTAMPTZ,
    joined_at           TIMESTAMPTZ,
    disabled_at         TIMESTAMPTZ,
    created_at          TIMESTAMPTZ  NOT NULL,
    updated_at          TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_distributor_members_user UNIQUE (user_id)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_distributor_members_email ON distributor_members (LOWER(email));
CREATE INDEX IF NOT EXISTS idx_distributor_members_company ON distributor_members (company_id);

-- Set-password links. Only the SHA-256 of the token is stored (64 hex characters).
CREATE TABLE IF NOT EXISTS distributor_invite_tokens (
    id         UUID PRIMARY KEY,
    member_id  UUID        NOT NULL REFERENCES distributor_members (id) ON DELETE CASCADE,
    token_hash VARCHAR(64) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    used_at    TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_distributor_invite_token UNIQUE (token_hash)
);
CREATE INDEX IF NOT EXISTS idx_distributor_invite_member ON distributor_invite_tokens (member_id);

-- Ship-to addresses. Deleting one stamps deleted_at, so orders that shipped there keep pointing at it;
-- the code is unique per company among the live ones only.
CREATE TABLE IF NOT EXISTS distributor_warehouses (
    id              UUID PRIMARY KEY,
    company_id      UUID         NOT NULL REFERENCES distributor_companies (id),
    name            VARCHAR(80)  NOT NULL,
    code            VARCHAR(16)  NOT NULL,
    address_line1   VARCHAR(120) NOT NULL,
    address_line2   VARCHAR(120),
    city            VARCHAR(80)  NOT NULL,
    region          VARCHAR(80)  NOT NULL,
    postal_code     VARCHAR(20),
    country         VARCHAR(80)  NOT NULL,
    contact_name    VARCHAR(80)  NOT NULL,
    contact_phone   VARCHAR(20)  NOT NULL,
    receiving_hours VARCHAR(80)  NOT NULL,
    notes           VARCHAR(300),
    is_default      BOOLEAN      NOT NULL DEFAULT FALSE,
    deleted_at      TIMESTAMPTZ,
    created_at      TIMESTAMPTZ  NOT NULL,
    updated_at      TIMESTAMPTZ  NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_distributor_warehouses_company ON distributor_warehouses (company_id);
CREATE UNIQUE INDEX IF NOT EXISTS uq_distributor_warehouses_code
    ON distributor_warehouses (company_id, UPPER(code)) WHERE deleted_at IS NULL;

DO $$
BEGIN
    IF to_regclass('public.countries') IS NOT NULL
       AND NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_distributor_companies_country') THEN
        ALTER TABLE distributor_companies ADD CONSTRAINT fk_distributor_companies_country
            FOREIGN KEY (country_id) REFERENCES countries (id);
    END IF;
    IF to_regclass('public.stores') IS NOT NULL
       AND NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_distributor_companies_store') THEN
        ALTER TABLE distributor_companies ADD CONSTRAINT fk_distributor_companies_store
            FOREIGN KEY (store_id) REFERENCES stores (id);
    END IF;
    IF to_regclass('public.users') IS NOT NULL
       AND NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_distributor_members_user') THEN
        ALTER TABLE distributor_members ADD CONSTRAINT fk_distributor_members_user
            FOREIGN KEY (user_id) REFERENCES users (id);
    END IF;
END $$;
