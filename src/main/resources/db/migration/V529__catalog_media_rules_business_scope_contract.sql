-- F-01q (contract): finish tenant scope for catalog media/tag/price-rule links.
--
-- Backfill from the category/item parents, guard ownership, add the missing
-- price_rules(business_id,id) key, and make every parent FK tenant-aware.
-- item_tags is currently unused by application code but remains a real table.

CREATE PROCEDURE f01q_backfill_catalog_media_rules_business_id()
BEGIN
    DECLARE affected INT DEFAULT 1;

    WHILE affected > 0 DO
        UPDATE category_images
           SET business_id = (SELECT c.business_id FROM categories c WHERE c.id = category_images.category_id)
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;

    SET affected = 1;
    WHILE affected > 0 DO
        UPDATE category_price_rules
           SET business_id = (SELECT c.business_id FROM categories c WHERE c.id = category_price_rules.category_id)
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;

    SET affected = 1;
    WHILE affected > 0 DO
        UPDATE item_images
           SET business_id = (SELECT i.business_id FROM items i WHERE i.id = item_images.item_id)
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;

    SET affected = 1;
    WHILE affected > 0 DO
        UPDATE item_tags
           SET business_id = (SELECT i.business_id FROM items i WHERE i.id = item_tags.item_id)
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;
END;

CALL f01q_backfill_catalog_media_rules_business_id();
DROP PROCEDURE f01q_backfill_catalog_media_rules_business_id;

CREATE TEMPORARY TABLE f01q_catalog_media_rules_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f01q_catalog_media_rules_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f01q_catalog_media_rules_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows FROM category_images x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM category_images x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM category_images x JOIN categories c ON c.id = x.category_id
   WHERE NOT (x.business_id <=> c.business_id)
  UNION ALL
  SELECT COUNT(*) FROM item_images x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM item_images x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM item_images x JOIN items i ON i.id = x.item_id
   WHERE NOT (x.business_id <=> i.business_id)
  UNION ALL
  SELECT COUNT(*) FROM item_tags x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM item_tags x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM item_tags x JOIN items i ON i.id = x.item_id
   WHERE NOT (x.business_id <=> i.business_id)
  UNION ALL
  SELECT COUNT(*) FROM category_price_rules x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM category_price_rules x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM category_price_rules x JOIN categories c ON c.id = x.category_id
   WHERE NOT (x.business_id <=> c.business_id)
  UNION ALL
  SELECT COUNT(*) FROM category_price_rules x JOIN price_rules p ON p.id = x.price_rule_id
   WHERE NOT (x.business_id <=> p.business_id)
) bad;

DROP TEMPORARY TABLE f01q_catalog_media_rules_guard;

ALTER TABLE price_rules
  ADD UNIQUE KEY uq_f01q_price_rules_bizid (business_id, id);

ALTER TABLE category_images
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_ci_business_category (business_id, category_id),
  DROP FOREIGN KEY fk_category_images_category,
  ADD CONSTRAINT fk_category_images_category_tnt FOREIGN KEY (business_id, category_id)
      REFERENCES categories (business_id, id) ON DELETE CASCADE,
  ADD CONSTRAINT fk_category_images_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);

ALTER TABLE item_images
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_ii_business_item (business_id, item_id),
  DROP FOREIGN KEY fk_item_images_item,
  ADD CONSTRAINT fk_item_images_item_tnt FOREIGN KEY (business_id, item_id)
      REFERENCES items (business_id, id) ON DELETE CASCADE,
  ADD CONSTRAINT fk_item_images_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);

ALTER TABLE item_tags
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_it_business_item (business_id, item_id),
  DROP FOREIGN KEY fk_item_tags_item,
  ADD CONSTRAINT fk_item_tags_item_tnt FOREIGN KEY (business_id, item_id)
      REFERENCES items (business_id, id) ON DELETE CASCADE,
  ADD CONSTRAINT fk_item_tags_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);

ALTER TABLE category_price_rules
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_cpr_business_category (business_id, category_id),
  ADD KEY idx_cpr_business_rule (business_id, price_rule_id),
  DROP FOREIGN KEY fk_cpr_category,
  ADD CONSTRAINT fk_cpr_category_tnt FOREIGN KEY (business_id, category_id)
      REFERENCES categories (business_id, id) ON DELETE CASCADE,
  DROP FOREIGN KEY fk_cpr_rule,
  ADD CONSTRAINT fk_cpr_rule_tnt FOREIGN KEY (business_id, price_rule_id)
      REFERENCES price_rules (business_id, id) ON DELETE CASCADE,
  ADD CONSTRAINT fk_cpr_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);
