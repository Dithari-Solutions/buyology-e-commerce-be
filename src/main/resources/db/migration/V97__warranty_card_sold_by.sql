-- The "Sold by" on a warranty card becomes part of the card.
--
-- It was a constant ("Buyology") put on the public lookup at read time, so renaming it would have rewritten
-- every card already printed and handed to a customer. From this release a card stores the seller when it is
-- issued ("Dithari" for new cards), like the product snapshot beside it.
--
-- warranty_cards
--   sold_by   written at issue. The cards issued before this release get the "Buyology" they were issued
--             with. A card the previous image issues during the deploy has NULL here, which the lookup also
--             reads as "Buyology", the name that image printed.
--
-- Safe alongside the previous image: nullable with no default, so the ALTER rewrites nothing and old code
-- neither reads nor writes it. lock_timeout as in V77: the public warranty lookup reads this table.
SET LOCAL lock_timeout = '5s';

ALTER TABLE warranty_cards
    ADD COLUMN IF NOT EXISTS sold_by VARCHAR(120);

UPDATE warranty_cards SET sold_by = 'Buyology' WHERE sold_by IS NULL;
