-- F-01c (contract): finish the sale_items tenant key.
--
-- V500 added business_id nullable and the application writers now stamp it.
-- This migration first runs the same bounded backfill as
-- scripts/backfill_sale_items_business_id.sql (2,000 rows per statement, repeated
-- until no NULL remains) so it is safe to deploy without a separate DBA step.
-- The script remains available to pre-run outside the deployment window.
--
-- It then refuses to alter the schema unless every row has a business, a valid
-- owning business, and the same business as its sale (and, when present, its
-- item and batch). Only then does it make the column NOT NULL and replace the
-- id-only FKs with tenant-aware composite FKs.

CREATE PROCEDURE f01c_backfill_sale_items_business_id()
BEGIN
    DECLARE affected INT DEFAULT 1;

    WHILE affected > 0 DO
        UPDATE sale_items
           SET business_id = (
               SELECT s.business_id
                 FROM sales s
                WHERE s.id = sale_items.sale_id
           )
         WHERE business_id IS NULL
         LIMIT 2000;

        SET affected = ROW_COUNT();
    END WHILE;
END;

CALL f01c_backfill_sale_items_business_id();
DROP PROCEDURE f01c_backfill_sale_items_business_id;

CREATE TEMPORARY TABLE f01c_sale_items_contract_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f01c_sale_items_contract_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f01c_sale_items_contract_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows
    FROM sale_items si
   WHERE si.business_id IS NULL
  UNION ALL
  SELECT COUNT(*)
    FROM sale_items si
    LEFT JOIN businesses b ON b.id = si.business_id
   WHERE si.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*)
    FROM sale_items si
    JOIN sales s ON s.id = si.sale_id
   WHERE NOT (si.business_id <=> s.business_id)
  UNION ALL
  SELECT COUNT(*)
    FROM sale_items si
    JOIN items i ON i.id = si.item_id
   WHERE si.item_id IS NOT NULL AND NOT (si.business_id <=> i.business_id)
  UNION ALL
  SELECT COUNT(*)
    FROM sale_items si
    JOIN inventory_batches ib ON ib.id = si.batch_id
   WHERE si.batch_id IS NOT NULL AND NOT (si.business_id <=> ib.business_id)
) bad;

DROP TEMPORARY TABLE f01c_sale_items_contract_guard;

ALTER TABLE sale_items
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_si_business_sale (business_id, sale_id),
  ADD KEY idx_si_business_item (business_id, item_id),
  ADD KEY idx_si_business_batch (business_id, batch_id),
  DROP FOREIGN KEY fk_si_sale,
  ADD CONSTRAINT fk_si_sale_tnt FOREIGN KEY (business_id, sale_id)
      REFERENCES sales (business_id, id),
  DROP FOREIGN KEY fk_si_item,
  ADD CONSTRAINT fk_si_item_tnt FOREIGN KEY (business_id, item_id)
      REFERENCES items (business_id, id),
  DROP FOREIGN KEY fk_si_batch,
  ADD CONSTRAINT fk_si_batch_tnt FOREIGN KEY (business_id, batch_id)
      REFERENCES inventory_batches (business_id, id),
  ADD CONSTRAINT fk_si_business_tnt FOREIGN KEY (business_id)
      REFERENCES businesses (id);
