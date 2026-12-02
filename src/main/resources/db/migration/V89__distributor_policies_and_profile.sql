-- Distributor commerce, part 6: the unpaid-order reminder stamp (one reminder per order, before the automatic
-- cancellation of unpaid bank-transfer orders) and the company profile's delivery notes, which the owner edits
-- from the dashboard. Entities: DistributorOrder, DistributorCompany.

ALTER TABLE distributor_orders ADD COLUMN IF NOT EXISTS unpaid_reminder_sent_at TIMESTAMPTZ;
ALTER TABLE distributor_companies ADD COLUMN IF NOT EXISTS delivery_notes VARCHAR(500);
CREATE INDEX IF NOT EXISTS idx_distributor_orders_unpaid_transfer ON distributor_orders (created_at)
    WHERE status = 'AWAITING_PAYMENT' AND payment_method = 'BANK_TRANSFER';
