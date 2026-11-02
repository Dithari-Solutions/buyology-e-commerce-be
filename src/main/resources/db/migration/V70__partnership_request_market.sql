-- Which partner site a request came from: 'IN' for in-business.buyology.online,
-- NULL for business.buyology.online. The dashboard lists each site separately.
-- No backfill: the form's market field ships in the same release as this column.
ALTER TABLE partnership_requests ADD COLUMN market VARCHAR(2);
CREATE INDEX idx_partnership_market_created ON partnership_requests (market, created_at DESC);
