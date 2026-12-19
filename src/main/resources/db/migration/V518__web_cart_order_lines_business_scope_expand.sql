-- F-01l (expand): web_cart_lines and web_order_lines inherit tenant scope from
-- their cart/order. Add the keys nullable now; the storefront writers stamp them
-- from the owning document. V519 backfills and applies the NOT NULL / FK contract.
ALTER TABLE web_cart_lines
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
ALTER TABLE web_order_lines
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
