-- F-01v (expand): supplier_product_pack_offers inherit scope from both their
-- supplier product and item pack option. Add the key nullable now; V539 backfills
-- and contracts. The table currently has no production creation path.
ALTER TABLE supplier_product_pack_offers
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
