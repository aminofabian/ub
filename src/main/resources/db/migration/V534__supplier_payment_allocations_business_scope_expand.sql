-- F-01t (expand): supplier_payment_allocations inherit tenant scope from the
-- supplier payment and invoice. Add the key nullable now; V535 backfills the
-- allocation and adds the missing supplier_payments composite key.
ALTER TABLE supplier_payment_allocations
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
