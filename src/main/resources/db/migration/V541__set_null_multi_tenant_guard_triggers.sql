-- F-01x: the five remaining tenant-to-tenant FKs use ON DELETE SET NULL.
-- MySQL/MariaDB reject a column-specific SET NULL list, and a plain composite
-- FK would try to null the NOT NULL business_id. Keep the SET NULL FK but add
-- BEFORE INSERT / BEFORE UPDATE triggers that reject a parent from another
-- business. Deletes keep the original SET NULL behaviour.

CREATE TEMPORARY TABLE f01x_set_null_tenant_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f01x_set_null_tenant_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f01x_set_null_tenant_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows FROM categories c JOIN tax_rates t ON t.id = c.default_tax_rate_id
   WHERE c.default_tax_rate_id IS NOT NULL AND NOT (c.business_id <=> t.business_id)
  UNION ALL
  SELECT COUNT(*) FROM store_items x JOIN branches b ON b.id = x.branch_id
   WHERE x.branch_id IS NOT NULL AND NOT (x.business_id <=> b.business_id)
  UNION ALL
  SELECT COUNT(*) FROM store_items x JOIN items i ON i.id = x.item_id
   WHERE x.item_id IS NOT NULL AND NOT (x.business_id <=> i.business_id)
  UNION ALL
  SELECT COUNT(*) FROM store_room_movements x JOIN items i ON i.id = x.item_id
   WHERE x.item_id IS NOT NULL AND NOT (x.business_id <=> i.business_id)
  UNION ALL
  SELECT COUNT(*) FROM store_room_movements x JOIN store_items si ON si.id = x.store_item_id
   WHERE x.store_item_id IS NOT NULL AND NOT (x.business_id <=> si.business_id)
) bad;

DROP TEMPORARY TABLE f01x_set_null_tenant_guard;

CREATE TRIGGER trg_f01x_categories_bi
BEFORE INSERT ON categories
FOR EACH ROW
BEGIN
  IF NEW.default_tax_rate_id IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM tax_rates t
     WHERE t.id = NEW.default_tax_rate_id
       AND t.business_id = NEW.business_id
  ) THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'default tax rate must belong to the category business';
  END IF;
END;

CREATE TRIGGER trg_f01x_categories_bu
BEFORE UPDATE ON categories
FOR EACH ROW
BEGIN
  IF NEW.default_tax_rate_id IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM tax_rates t
     WHERE t.id = NEW.default_tax_rate_id
       AND t.business_id = NEW.business_id
  ) THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'default tax rate must belong to the category business';
  END IF;
END;

CREATE TRIGGER trg_f01x_store_items_bi
BEFORE INSERT ON store_items
FOR EACH ROW
BEGIN
  IF (NEW.branch_id IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM branches b WHERE b.id = NEW.branch_id AND b.business_id = NEW.business_id))
     OR (NEW.item_id IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM items i WHERE i.id = NEW.item_id AND i.business_id = NEW.business_id)) THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'store item branch/item must belong to the store business';
  END IF;
END;

CREATE TRIGGER trg_f01x_store_items_bu
BEFORE UPDATE ON store_items
FOR EACH ROW
BEGIN
  IF (NEW.branch_id IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM branches b WHERE b.id = NEW.branch_id AND b.business_id = NEW.business_id))
     OR (NEW.item_id IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM items i WHERE i.id = NEW.item_id AND i.business_id = NEW.business_id)) THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'store item branch/item must belong to the store business';
  END IF;
END;

CREATE TRIGGER trg_f01x_store_room_movements_bi
BEFORE INSERT ON store_room_movements
FOR EACH ROW
BEGIN
  IF (NEW.item_id IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM items i WHERE i.id = NEW.item_id AND i.business_id = NEW.business_id))
     OR (NEW.store_item_id IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM store_items si WHERE si.id = NEW.store_item_id AND si.business_id = NEW.business_id)) THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'store room movement item/store item must belong to its business';
  END IF;
END;

CREATE TRIGGER trg_f01x_store_room_movements_bu
BEFORE UPDATE ON store_room_movements
FOR EACH ROW
BEGIN
  IF (NEW.item_id IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM items i WHERE i.id = NEW.item_id AND i.business_id = NEW.business_id))
     OR (NEW.store_item_id IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM store_items si WHERE si.id = NEW.store_item_id AND si.business_id = NEW.business_id)) THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'store room movement item/store item must belong to its business';
  END IF;
END;
