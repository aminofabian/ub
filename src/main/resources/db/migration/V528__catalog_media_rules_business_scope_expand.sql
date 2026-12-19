-- F-01q (expand): category_images, item_images, item_tags and category_price_rules
-- inherit tenant scope from their category/item/price-rule parent. Add nullable
-- keys now; the catalog/image/media writers stamp them. V529 backfills/contracts.
ALTER TABLE category_images
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
ALTER TABLE item_images
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
ALTER TABLE item_tags
  ADD COLUMN business_id CHAR(36) NULL;
ALTER TABLE category_price_rules
  ADD COLUMN business_id CHAR(36) NULL;
