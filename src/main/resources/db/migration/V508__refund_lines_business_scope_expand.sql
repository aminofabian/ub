-- F-01g (expand): refund_lines and refund_payments inherit tenant scope from
-- refunds. Add the keys nullable now; the refund writer stamps them from the
-- owning refund. V509 backfills and applies the NOT NULL / FK contract.
ALTER TABLE refund_lines
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
ALTER TABLE refund_payments
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
