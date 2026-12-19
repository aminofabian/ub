-- F-01e (expand): sale_payments inherits tenant scope from sales. Add the key
-- nullable now; all payment writers stamp it from the owning sale. V505 runs the
-- bounded backfill and then the NOT NULL / tenant-FK contract.
ALTER TABLE sale_payments
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
