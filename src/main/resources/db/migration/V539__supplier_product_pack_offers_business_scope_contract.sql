-- F-01v (contract): finish tenant scope for supplier product pack offers.
--
-- Backfill from supplier_products (the authoritative tenant for this override),
-- guard both parent ownerships, and replace both CASCADE FKs with tenant-aware
-- composite FKs.

CREATE PROCEDURE f01v_backfill_supplier_product_pack_offers_business_id()
BEGIN
    DECLARE affected INT DEFAULT 1;

    WHILE affected > 0 DO
        UPDATE supplier_product_pack_offers
           SET business_id = (
               SELECT sp.business_id FROM supplier_products sp
                WHERE sp.id = supplier_product_pack_offers.supplier_product_id
           )
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;
END;

CALL f01v_backfill_supplier_product_pack_offers_business_id();
DROP PROCEDURE f01v_backfill_supplier_product_pack_offers_business_id;

CREATE TEMPORARY TABLE f01v_supplier_product_pack_offers_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f01v_supplier_product_pack_offers_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f01v_supplier_product_pack_offers_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows FROM supplier_product_pack_offers x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM supplier_product_pack_offers x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM supplier_product_pack_offers x JOIN supplier_products sp ON sp.id = x.supplier_product_id
   WHERE NOT (x.business_id <=> sp.business_id)
  UNION ALL
  SELECT COUNT(*) FROM supplier_product_pack_offers x JOIN item_pack_options ipo ON ipo.id = x.item_pack_option_id
   WHERE NOT (x.business_id <=> ipo.business_id)
) bad;

DROP TEMPORARY TABLE f01v_supplier_product_pack_offers_guard;

ALTER TABLE supplier_product_pack_offers
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_sppo_business_product (business_id, supplier_product_id),
  ADD KEY idx_sppo_business_option (business_id, item_pack_option_id),
  DROP FOREIGN KEY fk_supplier_product_pack_offers_link,
  ADD CONSTRAINT fk_supplier_product_pack_offers_link_tnt FOREIGN KEY (business_id, supplier_product_id)
      REFERENCES supplier_products (business_id, id) ON DELETE CASCADE,
  DROP FOREIGN KEY fk_supplier_product_pack_offers_option,
  ADD CONSTRAINT fk_supplier_product_pack_offers_option_tnt FOREIGN KEY (business_id, item_pack_option_id)
      REFERENCES item_pack_options (business_id, id) ON DELETE CASCADE,
  ADD CONSTRAINT fk_supplier_product_pack_offers_business_tnt FOREIGN KEY (business_id)
      REFERENCES businesses (id);
