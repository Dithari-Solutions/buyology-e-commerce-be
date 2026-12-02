-- Distributor commerce, part 1: per-store stock.
--
-- A listing (store_products row) of a distributor's region store keeps its OWN on-hand count, so a
-- distributor sells the units Dithari delivered to it and nothing else: deliveries add to it, retail
-- checkout takes from it, cancellations and returns give back to it, and no ERPNext import or sync ever
-- writes it. Before this the delivered units were added to products.available_quantity, a count shared by
-- every store of every country (and refreshed from ERPNext), so the UAE store could sell units that were
-- sitting in India and an ERPNext import could wipe the distributor's stock.
--
-- NULL means "this listing has no own count" and is what every existing row gets: it sells from the
-- product-wide counts exactly as before. Only the distributor stock push ever sets it. A variant line keeps
-- using store_product_variants.stock, which was already per store.
--
-- order_items.store_stock_taken records, per line, that the order took its units from the store's own
-- count, so the release on cancellation gives them back to the same place even if the listing's mode
-- changed in between.
--
-- Safe beside the previous image during a deploy: it does not know either column. Its StoreProduct
-- writes leave stock_on_hand alone (it is not in its UPDATE), and its order_items INSERTs take the DEFAULT.
-- Same to_regclass guard as V55/V73: Flyway runs BEFORE Hibernate ddl-auto, so on a fresh database this is
-- a no-op and Hibernate creates the columns from the entities.
SET LOCAL lock_timeout = '5s';

DO $$
BEGIN
    IF to_regclass('public.store_products') IS NOT NULL THEN
        ALTER TABLE store_products ADD COLUMN IF NOT EXISTS stock_on_hand INTEGER;
        IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'store_products_stock_on_hand_non_negative') THEN
            -- The take is a conditional UPDATE (stock_on_hand >= qty), so a negative count is impossible
            -- through the code; this keeps it impossible for any other writer too.
            ALTER TABLE store_products ADD CONSTRAINT store_products_stock_on_hand_non_negative
                CHECK (stock_on_hand IS NULL OR stock_on_hand >= 0);
        END IF;
        -- The storefront asks "which of these products have a store with its own count" on every product
        -- list; the rows that do are few, so a partial index keeps that a cheap lookup.
        CREATE INDEX IF NOT EXISTS idx_store_products_own_stock
            ON store_products (product_id, store_id) WHERE stock_on_hand IS NOT NULL;
    END IF;

    IF to_regclass('public.order_items') IS NOT NULL THEN
        ALTER TABLE order_items ADD COLUMN IF NOT EXISTS store_stock_taken BOOLEAN NOT NULL DEFAULT FALSE;
    END IF;

    -- Listings checkpoint 1 already stocked (if it ran before this): start their own count at what is left of
    -- the delivered units, i.e. received minus what the store's paid retail orders took since the first
    -- delivery. On a database where checkpoint 1 never delivered anything this updates no row.
    IF to_regclass('public.distributor_store_stock') IS NOT NULL
       AND to_regclass('public.store_products') IS NOT NULL
       AND to_regclass('public.order_items') IS NOT NULL
       AND to_regclass('public.orders') IS NOT NULL THEN
        UPDATE store_products sp
           SET stock_on_hand = GREATEST(0, s.units_received - COALESCE((
                   SELECT SUM(oi.quantity)
                     FROM order_items oi
                     JOIN orders o ON o.id = oi.order_id
                    WHERE oi.store_id = s.store_id
                      AND oi.product_id = s.product_id
                      AND o.status NOT IN ('PENDING_PAYMENT', 'CANCELLED', 'FAILED')
                      AND o.deleted_at IS NULL
                      AND o.created_at >= COALESCE(s.first_received_at, s.created_at)), 0))
          FROM distributor_store_stock s
         WHERE sp.id = s.store_product_id
           AND sp.stock_on_hand IS NULL;
    END IF;
END $$;
