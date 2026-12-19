-- F-01m (expand): the four discount target/exclusion joins inherit tenant scope
-- from discounts. Add the keys nullable now; DiscountService.replaceTargets stamps
-- them from the owning discount. V521 backfills and contracts.
ALTER TABLE discount_items
  ADD COLUMN business_id CHAR(36) NULL;
ALTER TABLE discount_categories
  ADD COLUMN business_id CHAR(36) NULL;
ALTER TABLE discount_suppliers
  ADD COLUMN business_id CHAR(36) NULL;
ALTER TABLE discount_exclusions
  ADD COLUMN business_id CHAR(36) NULL;
