-- F-01m (contract): finish tenant scope on the four discount join tables.
--
-- Bounded backfill from discounts, then a zero-offenders guard before contract
-- DDL. This adds the missing discounts(business_id,id) key and replaces all eight
-- id-only join FKs with tenant-aware composite FKs.

CREATE PROCEDURE f01m_backfill_discount_joins_business_id()
BEGIN
    DECLARE affected INT DEFAULT 1;

    WHILE affected > 0 DO
        UPDATE discount_items
           SET business_id =
               (SELECT d.business_id FROM discounts d WHERE d.id = discount_items.discount_id)
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;

    SET affected = 1;
    WHILE affected > 0 DO
        UPDATE discount_categories
           SET business_id =
               (SELECT d.business_id FROM discounts d WHERE d.id = discount_categories.discount_id)
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;

    SET affected = 1;
    WHILE affected > 0 DO
        UPDATE discount_suppliers
           SET business_id =
               (SELECT d.business_id FROM discounts d WHERE d.id = discount_suppliers.discount_id)
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;

    SET affected = 1;
    WHILE affected > 0 DO
        UPDATE discount_exclusions
           SET business_id =
               (SELECT d.business_id FROM discounts d WHERE d.id = discount_exclusions.discount_id)
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;
END;

CALL f01m_backfill_discount_joins_business_id();
DROP PROCEDURE f01m_backfill_discount_joins_business_id;

CREATE TEMPORARY TABLE f01m_discount_joins_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f01m_discount_joins_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f01m_discount_joins_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows FROM discount_items x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM discount_items x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM discount_items x JOIN discounts d ON d.id = x.discount_id
   WHERE NOT (x.business_id <=> d.business_id)
  UNION ALL
  SELECT COUNT(*) FROM discount_items x JOIN items i ON i.id = x.item_id
   WHERE NOT (x.business_id <=> i.business_id)
  UNION ALL
  SELECT COUNT(*) FROM discount_categories x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM discount_categories x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM discount_categories x JOIN discounts d ON d.id = x.discount_id
   WHERE NOT (x.business_id <=> d.business_id)
  UNION ALL
  SELECT COUNT(*) FROM discount_categories x JOIN categories c ON c.id = x.category_id
   WHERE NOT (x.business_id <=> c.business_id)
  UNION ALL
  SELECT COUNT(*) FROM discount_suppliers x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM discount_suppliers x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM discount_suppliers x JOIN discounts d ON d.id = x.discount_id
   WHERE NOT (x.business_id <=> d.business_id)
  UNION ALL
  SELECT COUNT(*) FROM discount_suppliers x JOIN suppliers s ON s.id = x.supplier_id
   WHERE NOT (x.business_id <=> s.business_id)
  UNION ALL
  SELECT COUNT(*) FROM discount_exclusions x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM discount_exclusions x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM discount_exclusions x JOIN discounts d ON d.id = x.discount_id
   WHERE NOT (x.business_id <=> d.business_id)
  UNION ALL
  SELECT COUNT(*) FROM discount_exclusions x JOIN items i ON i.id = x.item_id
   WHERE NOT (x.business_id <=> i.business_id)
) bad;

DROP TEMPORARY TABLE f01m_discount_joins_guard;

ALTER TABLE discounts
  ADD UNIQUE KEY uq_f01m_discounts_bizid (business_id, id);

ALTER TABLE discount_items
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_di_business_discount (business_id, discount_id),
  ADD KEY idx_di_business_item (business_id, item_id),
  DROP FOREIGN KEY fk_di_discount,
  ADD CONSTRAINT fk_di_discount_tnt FOREIGN KEY (business_id, discount_id)
      REFERENCES discounts (business_id, id) ON DELETE CASCADE,
  DROP FOREIGN KEY fk_di_item,
  ADD CONSTRAINT fk_di_item_tnt FOREIGN KEY (business_id, item_id)
      REFERENCES items (business_id, id) ON DELETE CASCADE,
  ADD CONSTRAINT fk_di_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);

ALTER TABLE discount_categories
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_dc_business_discount (business_id, discount_id),
  ADD KEY idx_dc_business_category (business_id, category_id),
  DROP FOREIGN KEY fk_dc_discount,
  ADD CONSTRAINT fk_dc_discount_tnt FOREIGN KEY (business_id, discount_id)
      REFERENCES discounts (business_id, id) ON DELETE CASCADE,
  DROP FOREIGN KEY fk_dc_category,
  ADD CONSTRAINT fk_dc_category_tnt FOREIGN KEY (business_id, category_id)
      REFERENCES categories (business_id, id) ON DELETE CASCADE,
  ADD CONSTRAINT fk_dc_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);

ALTER TABLE discount_suppliers
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_ds_business_discount (business_id, discount_id),
  ADD KEY idx_ds_business_supplier (business_id, supplier_id),
  DROP FOREIGN KEY fk_ds_discount,
  ADD CONSTRAINT fk_ds_discount_tnt FOREIGN KEY (business_id, discount_id)
      REFERENCES discounts (business_id, id) ON DELETE CASCADE,
  DROP FOREIGN KEY fk_ds_supplier,
  ADD CONSTRAINT fk_ds_supplier_tnt FOREIGN KEY (business_id, supplier_id)
      REFERENCES suppliers (business_id, id) ON DELETE CASCADE,
  ADD CONSTRAINT fk_ds_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);

ALTER TABLE discount_exclusions
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_de_business_discount (business_id, discount_id),
  ADD KEY idx_de_business_item (business_id, item_id),
  DROP FOREIGN KEY fk_de_discount,
  ADD CONSTRAINT fk_de_discount_tnt FOREIGN KEY (business_id, discount_id)
      REFERENCES discounts (business_id, id) ON DELETE CASCADE,
  DROP FOREIGN KEY fk_de_item,
  ADD CONSTRAINT fk_de_item_tnt FOREIGN KEY (business_id, item_id)
      REFERENCES items (business_id, id) ON DELETE CASCADE,
  ADD CONSTRAINT fk_de_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);
