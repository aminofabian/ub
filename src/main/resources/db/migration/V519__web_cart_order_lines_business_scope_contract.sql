-- F-01l (contract): finish tenant scope on web_cart_lines and web_order_lines.
--
-- Bounded backfill from web_carts/web_orders, then a zero-offenders guard before
-- contract DDL. This adds the missing web_carts and web_orders (business_id,id)
-- keys and replaces the four id-only FKs with tenant-aware FKs.

CREATE PROCEDURE f01l_backfill_web_cart_order_lines_business_id()
BEGIN
    DECLARE affected INT DEFAULT 1;

    WHILE affected > 0 DO
        UPDATE web_cart_lines
           SET business_id = (
               SELECT wc.business_id
                 FROM web_carts wc
                WHERE wc.id = web_cart_lines.cart_id
           )
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;

    SET affected = 1;
    WHILE affected > 0 DO
        UPDATE web_order_lines
           SET business_id = (
               SELECT wo.business_id
                 FROM web_orders wo
                WHERE wo.id = web_order_lines.order_id
           )
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;
END;

CALL f01l_backfill_web_cart_order_lines_business_id();
DROP PROCEDURE f01l_backfill_web_cart_order_lines_business_id;

CREATE TEMPORARY TABLE f01l_web_cart_order_lines_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f01l_web_cart_order_lines_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f01l_web_cart_order_lines_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows FROM web_cart_lines x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM web_cart_lines x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM web_cart_lines x JOIN web_carts wc ON wc.id = x.cart_id
   WHERE NOT (x.business_id <=> wc.business_id)
  UNION ALL
  SELECT COUNT(*) FROM web_cart_lines x JOIN items i ON i.id = x.item_id
   WHERE NOT (x.business_id <=> i.business_id)
  UNION ALL
  SELECT COUNT(*) FROM web_order_lines x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM web_order_lines x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM web_order_lines x JOIN web_orders wo ON wo.id = x.order_id
   WHERE NOT (x.business_id <=> wo.business_id)
  UNION ALL
  SELECT COUNT(*) FROM web_order_lines x JOIN items i ON i.id = x.item_id
   WHERE NOT (x.business_id <=> i.business_id)
) bad;

DROP TEMPORARY TABLE f01l_web_cart_order_lines_guard;

ALTER TABLE web_carts
  ADD UNIQUE KEY uq_f01l_web_carts_bizid (business_id, id);
ALTER TABLE web_orders
  ADD UNIQUE KEY uq_f01l_web_orders_bizid (business_id, id);

ALTER TABLE web_cart_lines
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_wcl_business_cart (business_id, cart_id),
  ADD KEY idx_wcl_business_item (business_id, item_id),
  DROP FOREIGN KEY fk_web_cart_lines_cart,
  ADD CONSTRAINT fk_wcl_cart_tnt FOREIGN KEY (business_id, cart_id)
      REFERENCES web_carts (business_id, id) ON DELETE CASCADE,
  DROP FOREIGN KEY fk_web_cart_lines_item,
  ADD CONSTRAINT fk_wcl_item_tnt FOREIGN KEY (business_id, item_id)
      REFERENCES items (business_id, id),
  ADD CONSTRAINT fk_wcl_business_tnt FOREIGN KEY (business_id)
      REFERENCES businesses (id);

ALTER TABLE web_order_lines
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_wol_business_order (business_id, order_id),
  ADD KEY idx_wol_business_item (business_id, item_id),
  DROP FOREIGN KEY fk_web_order_lines_order,
  ADD CONSTRAINT fk_wol_order_tnt FOREIGN KEY (business_id, order_id)
      REFERENCES web_orders (business_id, id) ON DELETE CASCADE,
  DROP FOREIGN KEY fk_web_order_lines_item,
  ADD CONSTRAINT fk_wol_item_tnt FOREIGN KEY (business_id, item_id)
      REFERENCES items (business_id, id),
  ADD CONSTRAINT fk_wol_business_tnt FOREIGN KEY (business_id)
      REFERENCES businesses (id);
