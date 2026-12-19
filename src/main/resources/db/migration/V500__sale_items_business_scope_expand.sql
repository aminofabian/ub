-- F-01c (expand): sale_items inherits tenant scope from sales, so it could not
-- carry a tenant-aware FK. Add the key nullable now; existing rows are filled by
-- the bounded operator backfill in scripts/backfill_sale_items_business_id.sql.
-- New writes set it from the owning sale in SaleService and both desktop sync
-- directions. NOT NULL and the composite FKs belong to the later contract step.
ALTER TABLE sale_items
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
