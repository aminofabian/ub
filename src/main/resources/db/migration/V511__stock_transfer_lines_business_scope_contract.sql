-- F-01h (contract): finish stock_transfer_lines tenant scope.
--
-- Bounded backfill from stock_transfers, then a zero-offenders guard before any
-- contract DDL. Add the missing stock_transfers(business_id,id) key, make the
-- line key NOT NULL and replace the id-only FKs with tenant-aware FKs. The
-- existing ON DELETE CASCADE from stock_transfers is preserved.

CREATE PROCEDURE f01h_backfill_stock_transfer_lines_business_id()
BEGIN
    DECLARE affected INT DEFAULT 1;

    WHILE affected > 0 DO
        UPDATE stock_transfer_lines
           SET business_id = (
               SELECT st.business_id
                 FROM stock_transfers st
                WHERE st.id = stock_transfer_lines.transfer_id
           )
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;
END;

CALL f01h_backfill_stock_transfer_lines_business_id();
DROP PROCEDURE f01h_backfill_stock_transfer_lines_business_id;

CREATE TEMPORARY TABLE f01h_stock_transfer_lines_contract_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f01h_stock_transfer_lines_contract_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f01h_stock_transfer_lines_contract_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows FROM stock_transfer_lines x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM stock_transfer_lines x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM stock_transfer_lines x JOIN stock_transfers st ON st.id = x.transfer_id
   WHERE NOT (x.business_id <=> st.business_id)
  UNION ALL
  SELECT COUNT(*) FROM stock_transfer_lines x JOIN items i ON i.id = x.item_id
   WHERE NOT (x.business_id <=> i.business_id)
) bad;

DROP TEMPORARY TABLE f01h_stock_transfer_lines_contract_guard;

ALTER TABLE stock_transfers
  ADD UNIQUE KEY uq_f01h_stock_transfers_bizid (business_id, id);

ALTER TABLE stock_transfer_lines
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_stl_business_transfer (business_id, transfer_id),
  ADD KEY idx_stl_business_item (business_id, item_id),
  DROP FOREIGN KEY fk_stock_transfer_lines_transfer,
  ADD CONSTRAINT fk_stl_transfer_tnt FOREIGN KEY (business_id, transfer_id)
      REFERENCES stock_transfers (business_id, id) ON DELETE CASCADE,
  DROP FOREIGN KEY fk_stock_transfer_lines_item,
  ADD CONSTRAINT fk_stl_item_tnt FOREIGN KEY (business_id, item_id)
      REFERENCES items (business_id, id),
  ADD CONSTRAINT fk_stl_business_tnt FOREIGN KEY (business_id)
      REFERENCES businesses (id);
