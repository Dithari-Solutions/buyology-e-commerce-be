-- One row per Paymob checkout opened to repay B2B credit: the signed Paymob order id and the exact
-- amount, which is what a callback is now matched on. The reference we send Paymob is not covered by
-- its signature, so routing on it let a member reuse a signed callback to clear a debt.
--
-- A new table takes no lock on a live one, and the previous image never reads it, so a rollback or
-- both images running during a deploy are safe. A payback opened by the previous image simply has no
-- row here and takes the gateway-proven route in PaymentService.
--
-- Guarded with to_regclass because Flyway runs BEFORE Hibernate ddl-auto: on a fresh database
-- credit_usages does not exist yet and Hibernate creates this table from the entity instead. No
-- foreign key to credit_usages, which would take a lock on that table. Mirrors V22.
DO $$
BEGIN
    IF to_regclass('public.credit_usages') IS NOT NULL THEN

        CREATE TABLE IF NOT EXISTS credit_payback_attempts (
          id UUID PRIMARY KEY,
          usage_id UUID NOT NULL,
          paymob_order_id BIGINT NOT NULL,
          merchant_order_id VARCHAR(100) NOT NULL,
          amount_cents BIGINT NOT NULL,
          currency VARCHAR(10) NOT NULL,
          settled_at TIMESTAMPTZ,
          created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
          CONSTRAINT uq_credit_payback_attempts_paymob_order UNIQUE (paymob_order_id)
        );

        CREATE INDEX IF NOT EXISTS idx_credit_payback_attempts_usage ON credit_payback_attempts(usage_id);

    END IF;
END $$;
