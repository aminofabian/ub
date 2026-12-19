-- F-01n (contract): finish stock_take_line_batches tenant scope.
--
-- Backfill from stock_take_lines, guard business/line/batch ownership, align the
-- legacy VARCHAR keys to CHAR, and add the tenant-aware line plus the previously
-- missing inventory_batch FK. The line cascade is preserved.

CREATE PROCEDURE f01n_backfill_stock_take_line_batches_business_id()
BEGIN
    DECLARE affected INT DEFAULT 1;

    WHILE affected > 0 DO
        UPDATE stock_take_line_batches
           SET business_id = (
               SELECT sl.business_id
                 FROM stock_take_lines sl
                WHERE sl.id = stock_take_line_batches.line_id
           )
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;
END;

CALL f01n_backfill_stock_take_line_batches_business_id();
DROP PROCEDURE f01n_backfill_stock_take_line_batches_business_id;

CREATE TEMPORARY TABLE f01n_stock_take_line_batches_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f01n_stock_take_line_batches_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f01n_stock_take_line_batches_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows FROM stock_take_line_batches x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM stock_take_line_batches x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM stock_take_line_batches x JOIN stock_take_lines sl ON sl.id = x.line_id
   WHERE NOT (x.business_id <=> sl.business_id)
  UNION ALL
  SELECT COUNT(*) FROM stock_take_line_batches x JOIN inventory_batches ib ON ib.id = x.batch_id
   WHERE NOT (x.business_id <=> ib.business_id)
) bad;

DROP TEMPORARY TABLE f01n_stock_take_line_batches_guard;

ALTER TABLE stock_take_line_batches
  DROP FOREIGN KEY fk_stlb_line;

ALTER TABLE stock_take_line_batches
  MODIFY COLUMN line_id CHAR(36) NOT NULL,
  MODIFY COLUMN batch_id CHAR(36) NOT NULL;

ALTER TABLE stock_take_lines
  ADD UNIQUE KEY uq_f01n_stock_take_lines_bizid (business_id, id);

ALTER TABLE stock_take_line_batches
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_stlb_business_line (business_id, line_id),
  ADD KEY idx_stlb_business_batch (business_id, batch_id),
  ADD CONSTRAINT fk_stlb_line_tnt FOREIGN KEY (business_id, line_id)
      REFERENCES stock_take_lines (business_id, id) ON DELETE CASCADE,
  ADD CONSTRAINT fk_stlb_batch_tnt FOREIGN KEY (business_id, batch_id)
      REFERENCES inventory_batches (business_id, id),
  ADD CONSTRAINT fk_stlb_business_tnt FOREIGN KEY (business_id)
      REFERENCES businesses (id);
