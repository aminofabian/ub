-- F-01u (expand): supplier_products and supplier_contacts inherit tenant scope
-- from suppliers (a supplier product must also match its item's tenant).
-- Add the keys nullable now; V537 backfills and contracts.
ALTER TABLE supplier_products
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
ALTER TABLE supplier_contacts
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
