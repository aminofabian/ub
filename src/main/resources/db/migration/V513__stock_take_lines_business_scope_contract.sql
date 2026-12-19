-- F-01i (contract): finish stock_take_lines tenant scope.
--
-- Bounded backfill from stock_take_sessions, then a zero-offenders guard before
-- any contract DDL. Add the missing stock_take_sessions(business_id,id) key,
-- make the line key NOT NULL and replace the id-only FKs with tenant-aware FKs.
-- The existing ON DELETE CASCADE from stock_take_sessions is preserved.

CREATE PROCEDURE f01i_backfill_stock_take_lines_business_id()
BEGIN
    DECLARE affected INT DEFAULT 1;

    WHILE affected > 0 DO
        UPDATE stock_take_lines
           SET business_id = (
               SELECT sts.business_id
                 FROM stock_take_sessions sts
                WHERE sts.id = stock_take_lines.session_id
           )
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;
END;

CALL f01i_backfill_stock_take_lines_business_id();
DROP PROCEDURE f01i_backfill_stock_take_lines_business_id;

CREATE TEMPORARY TABLE f01i_stock_take_lines_contract_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f01i_stock_take_lines_contract_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f01i_stock_take_lines_contract_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows FROM stock_take_lines x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM stock_take_lines x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM stock_take_lines x JOIN stock_take_sessions sts ON sts.id = x.session_id
   WHERE NOT (x.business_id <=> sts.business_id)
  UNION ALL
  SELECT COUNT(*) FROM stock_take_lines x JOIN items i ON i.id = x.item_id
   WHERE NOT (x.business_id <=> i.business_id)
) bad;

DROP TEMPORARY TABLE f01i_stock_take_lines_contract_guard;

ALTER TABLE stock_take_sessions
  ADD UNIQUE KEY uq_f01i_stock_take_sessions_bizid (business_id, id);

ALTER TABLE stock_take_lines
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_stkl_business_session (business_id, session_id),
  ADD KEY idx_stkl_business_item (business_id, item_id),
  DROP FOREIGN KEY fk_stake_lines_session,
  ADD CONSTRAINT fk_stake_lines_session_tnt FOREIGN KEY (business_id, session_id)
      REFERENCES stock_take_sessions (business_id, id) ON DELETE CASCADE,
  DROP FOREIGN KEY fk_stake_lines_item,
  ADD CONSTRAINT fk_stake_lines_item_tnt FOREIGN KEY (business_id, item_id)
      REFERENCES items (business_id, id),
  ADD CONSTRAINT fk_stake_lines_business_tnt FOREIGN KEY (business_id)
      REFERENCES businesses (id);
