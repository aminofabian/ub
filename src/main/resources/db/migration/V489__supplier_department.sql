-- The shop department this supplier belongs to. Null means every department.
-- Product links still count; this lets a supplier show up before any product is linked.

ALTER TABLE suppliers
  ADD COLUMN item_type_id VARCHAR(36) NULL;
