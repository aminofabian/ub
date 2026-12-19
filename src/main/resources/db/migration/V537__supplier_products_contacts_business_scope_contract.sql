-- F-01u (contract): finish tenant scope for supplier catalog links and contacts.
--
-- Backfill from suppliers, guard supplier/item ownership, add the missing
-- supplier_products(business_id,id) key (needed by pack offers), and replace
-- all three id-only FKs with tenant-aware FKs.

CREATE PROCEDURE f01u_backfill_supplier_products_contacts_business_id()
BEGIN
    DECLARE affected INT DEFAULT 1;

    WHILE affected > 0 DO
        UPDATE supplier_products
           SET business_id = (SELECT s.business_id FROM suppliers s WHERE s.id = supplier_products.supplier_id)
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;

    SET affected = 1;
    WHILE affected > 0 DO
        UPDATE supplier_contacts
           SET business_id = (SELECT s.business_id FROM suppliers s WHERE s.id = supplier_contacts.supplier_id)
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;
END;

CALL f01u_backfill_supplier_products_contacts_business_id();
DROP PROCEDURE f01u_backfill_supplier_products_contacts_business_id;

CREATE TEMPORARY TABLE f01u_supplier_products_contacts_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f01u_supplier_products_contacts_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f01u_supplier_products_contacts_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows FROM supplier_products x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM supplier_products x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM supplier_products x JOIN suppliers s ON s.id = x.supplier_id
   WHERE NOT (x.business_id <=> s.business_id)
  UNION ALL
  SELECT COUNT(*) FROM supplier_products x JOIN items i ON i.id = x.item_id
   WHERE NOT (x.business_id <=> i.business_id)
  UNION ALL
  SELECT COUNT(*) FROM supplier_contacts x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM supplier_contacts x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM supplier_contacts x JOIN suppliers s ON s.id = x.supplier_id
   WHERE NOT (x.business_id <=> s.business_id)
) bad;

DROP TEMPORARY TABLE f01u_supplier_products_contacts_guard;

ALTER TABLE supplier_products
  ADD UNIQUE KEY uq_f01u_supplier_products_bizid (business_id, id);

ALTER TABLE supplier_products
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_sprod_business_supplier (business_id, supplier_id),
  ADD KEY idx_sprod_business_item (business_id, item_id),
  DROP FOREIGN KEY fk_supplier_products_supplier,
  ADD CONSTRAINT fk_supplier_products_supplier_tnt FOREIGN KEY (business_id, supplier_id)
      REFERENCES suppliers (business_id, id),
  DROP FOREIGN KEY fk_supplier_products_item,
  ADD CONSTRAINT fk_supplier_products_item_tnt FOREIGN KEY (business_id, item_id)
      REFERENCES items (business_id, id),
  ADD CONSTRAINT fk_supplier_products_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);

ALTER TABLE supplier_contacts
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_scontact_business_supplier (business_id, supplier_id),
  DROP FOREIGN KEY fk_supplier_contacts_supplier,
  ADD CONSTRAINT fk_supplier_contacts_supplier_tnt FOREIGN KEY (business_id, supplier_id)
      REFERENCES suppliers (business_id, id),
  ADD CONSTRAINT fk_supplier_contacts_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);
