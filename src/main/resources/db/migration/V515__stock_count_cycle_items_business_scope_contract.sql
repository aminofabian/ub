-- F-01j (contract): finish stock_count_cycle_items tenant scope.
--
-- Bounded backfill from stock_count_cycles, then a zero-offenders guard before
-- contract DDL. Besides the cycle FK, this adds the missing item FK and optional
-- session FK (both currently absent at the schema level), all tenant-aware.

CREATE PROCEDURE f01j_backfill_stock_count_cycle_items_business_id()
BEGIN
    DECLARE affected INT DEFAULT 1;

    WHILE affected > 0 DO
        UPDATE stock_count_cycle_items
           SET business_id = (
               SELECT scc.business_id
                 FROM stock_count_cycles scc
                WHERE scc.id = stock_count_cycle_items.cycle_id
           )
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;
END;

CALL f01j_backfill_stock_count_cycle_items_business_id();
DROP PROCEDURE f01j_backfill_stock_count_cycle_items_business_id;

CREATE TEMPORARY TABLE f01j_stock_count_cycle_items_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f01j_stock_count_cycle_items_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f01j_stock_count_cycle_items_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows FROM stock_count_cycle_items x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM stock_count_cycle_items x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM stock_count_cycle_items x JOIN stock_count_cycles c ON c.id = x.cycle_id
   WHERE NOT (x.business_id <=> c.business_id)
  UNION ALL
  SELECT COUNT(*) FROM stock_count_cycle_items x JOIN items i ON i.id = x.item_id
   WHERE NOT (x.business_id <=> i.business_id)
  UNION ALL
  SELECT COUNT(*) FROM stock_count_cycle_items x JOIN stock_take_sessions sts ON sts.id = x.session_id
   WHERE x.session_id IS NOT NULL AND NOT (x.business_id <=> sts.business_id)
) bad;

DROP TEMPORARY TABLE f01j_stock_count_cycle_items_guard;

ALTER TABLE stock_count_cycle_items
  DROP FOREIGN KEY fk_stock_count_cycle_item_cycle;
ALTER TABLE stock_count_cycles
  DROP FOREIGN KEY fk_tntbiz_067_stock_count_cycles;

-- The original line table used VARCHAR(36) for these reference columns while
-- the items/session parents use CHAR(36). Align the whole reference chain on
-- CHAR(36) before adding the composite constraints and recreate the parent FK.
ALTER TABLE stock_count_cycle_items
  MODIFY COLUMN cycle_id CHAR(36) NOT NULL,
  MODIFY COLUMN item_id CHAR(36) NOT NULL,
  MODIFY COLUMN session_id CHAR(36) NULL;

ALTER TABLE stock_count_cycles
  MODIFY COLUMN id CHAR(36) NOT NULL,
  MODIFY COLUMN business_id CHAR(36) NOT NULL;

ALTER TABLE stock_count_cycles
  ADD UNIQUE KEY uq_f01j_stock_count_cycles_bizid (business_id, id);
ALTER TABLE stock_count_cycles
  ADD CONSTRAINT fk_tntbiz_067_stock_count_cycles FOREIGN KEY (business_id)
      REFERENCES businesses (id);

ALTER TABLE stock_count_cycle_items
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_scci_business_cycle (business_id, cycle_id),
  ADD KEY idx_scci_business_item (business_id, item_id),
  ADD KEY idx_scci_business_session (business_id, session_id),
  ADD CONSTRAINT fk_scci_cycle_tnt FOREIGN KEY (business_id, cycle_id)
      REFERENCES stock_count_cycles (business_id, id),
  ADD CONSTRAINT fk_scci_item_tnt FOREIGN KEY (business_id, item_id)
      REFERENCES items (business_id, id),
  ADD CONSTRAINT fk_scci_session_tnt FOREIGN KEY (business_id, session_id)
      REFERENCES stock_take_sessions (business_id, id),
  ADD CONSTRAINT fk_scci_business_tnt FOREIGN KEY (business_id)
      REFERENCES businesses (id);
