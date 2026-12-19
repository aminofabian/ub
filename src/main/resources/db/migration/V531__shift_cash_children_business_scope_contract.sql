-- F-01r (contract): finish tenant scope on all six shift/cash child tables.
--
-- Backfill from shifts, guard business/shift/user ownership, and replace every
-- id-only parent FK with a tenant-aware composite. All existing delete rules
-- are RESTRICT, so no cascade is introduced.

CREATE PROCEDURE f01r_backfill_shift_cash_children_business_id()
BEGIN
    DECLARE affected INT DEFAULT 1;

    WHILE affected > 0 DO
        UPDATE cash_drawer_movements
           SET business_id = (SELECT s.business_id FROM shifts s WHERE s.id = cash_drawer_movements.shift_id)
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;

    SET affected = 1;
    WHILE affected > 0 DO
        UPDATE cash_drawouts
           SET business_id = (SELECT s.business_id FROM shifts s WHERE s.id = cash_drawouts.shift_id)
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;

    SET affected = 1;
    WHILE affected > 0 DO
        UPDATE shift_audit_logs
           SET business_id = (SELECT s.business_id FROM shifts s WHERE s.id = shift_audit_logs.shift_id)
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;

    SET affected = 1;
    WHILE affected > 0 DO
        UPDATE shift_denominations
           SET business_id = (SELECT s.business_id FROM shifts s WHERE s.id = shift_denominations.shift_id)
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;

    SET affected = 1;
    WHILE affected > 0 DO
        UPDATE shift_expenses
           SET business_id = (SELECT s.business_id FROM shifts s WHERE s.id = shift_expenses.shift_id)
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;

    SET affected = 1;
    WHILE affected > 0 DO
        UPDATE shift_notes
           SET business_id = (SELECT s.business_id FROM shifts s WHERE s.id = shift_notes.shift_id)
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;
END;

CALL f01r_backfill_shift_cash_children_business_id();
DROP PROCEDURE f01r_backfill_shift_cash_children_business_id;

CREATE TEMPORARY TABLE f01r_shift_cash_children_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f01r_shift_cash_children_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f01r_shift_cash_children_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows FROM cash_drawer_movements x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM cash_drawer_movements x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM cash_drawer_movements x JOIN shifts s ON s.id = x.shift_id
   WHERE NOT (x.business_id <=> s.business_id)
  UNION ALL
  SELECT COUNT(*) FROM cash_drawer_movements x JOIN users u ON u.id = x.performed_by
   WHERE x.performed_by IS NOT NULL AND NOT (x.business_id <=> u.business_id)
  UNION ALL
  SELECT COUNT(*) FROM cash_drawouts x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM cash_drawouts x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM cash_drawouts x JOIN shifts s ON s.id = x.shift_id
   WHERE NOT (x.business_id <=> s.business_id)
  UNION ALL
  SELECT COUNT(*) FROM cash_drawouts x JOIN users u ON u.id = x.initiated_by
   WHERE NOT (x.business_id <=> u.business_id)
  UNION ALL
  SELECT COUNT(*) FROM cash_drawouts x JOIN users u ON u.id = x.approved_by
   WHERE x.approved_by IS NOT NULL AND NOT (x.business_id <=> u.business_id)
  UNION ALL
  SELECT COUNT(*) FROM cash_drawouts x JOIN users u ON u.id = x.rejected_by
   WHERE x.rejected_by IS NOT NULL AND NOT (x.business_id <=> u.business_id)
  UNION ALL
  SELECT COUNT(*) FROM cash_drawouts x JOIN users u ON u.id = x.voided_by
   WHERE x.voided_by IS NOT NULL AND NOT (x.business_id <=> u.business_id)
  UNION ALL
  SELECT COUNT(*) FROM shift_audit_logs x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM shift_audit_logs x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM shift_audit_logs x JOIN shifts s ON s.id = x.shift_id
   WHERE NOT (x.business_id <=> s.business_id)
  UNION ALL
  SELECT COUNT(*) FROM shift_denominations x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM shift_denominations x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM shift_denominations x JOIN shifts s ON s.id = x.shift_id
   WHERE NOT (x.business_id <=> s.business_id)
  UNION ALL
  SELECT COUNT(*) FROM shift_expenses x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM shift_expenses x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM shift_expenses x JOIN shifts s ON s.id = x.shift_id
   WHERE NOT (x.business_id <=> s.business_id)
  UNION ALL
  SELECT COUNT(*) FROM shift_expenses x JOIN users u ON u.id = x.authorised_by
   WHERE x.authorised_by IS NOT NULL AND NOT (x.business_id <=> u.business_id)
  UNION ALL
  SELECT COUNT(*) FROM shift_notes x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM shift_notes x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM shift_notes x JOIN shifts s ON s.id = x.shift_id
   WHERE NOT (x.business_id <=> s.business_id)
  UNION ALL
  SELECT COUNT(*) FROM shift_notes x JOIN users u ON u.id = x.author_id
   WHERE NOT (x.business_id <=> u.business_id)
) bad;

DROP TEMPORARY TABLE f01r_shift_cash_children_guard;

ALTER TABLE cash_drawer_movements
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_cdm_business_shift (business_id, shift_id),
  ADD KEY idx_cdm_business_performed_by (business_id, performed_by),
  DROP FOREIGN KEY fk_cdm_shift,
  ADD CONSTRAINT fk_cdm_shift_tnt FOREIGN KEY (business_id, shift_id)
      REFERENCES shifts (business_id, id),
  DROP FOREIGN KEY fk_cdm_performed_by,
  ADD CONSTRAINT fk_cdm_performed_by_tnt FOREIGN KEY (business_id, performed_by)
      REFERENCES users (business_id, id),
  ADD CONSTRAINT fk_cdm_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);

ALTER TABLE cash_drawouts
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_cd_business_shift (business_id, shift_id),
  ADD KEY idx_cd_business_initiator (business_id, initiated_by),
  ADD KEY idx_cd_business_approver (business_id, approved_by),
  ADD KEY idx_cd_business_rejector (business_id, rejected_by),
  ADD KEY idx_cd_business_voider (business_id, voided_by),
  DROP FOREIGN KEY fk_cash_drawouts_shift,
  ADD CONSTRAINT fk_cash_drawouts_shift_tnt FOREIGN KEY (business_id, shift_id)
      REFERENCES shifts (business_id, id),
  DROP FOREIGN KEY fk_cash_drawouts_initiated_by,
  ADD CONSTRAINT fk_cash_drawouts_initiated_by_tnt FOREIGN KEY (business_id, initiated_by)
      REFERENCES users (business_id, id),
  DROP FOREIGN KEY fk_cash_drawouts_approved_by,
  ADD CONSTRAINT fk_cash_drawouts_approved_by_tnt FOREIGN KEY (business_id, approved_by)
      REFERENCES users (business_id, id),
  DROP FOREIGN KEY fk_cash_drawouts_rejected_by,
  ADD CONSTRAINT fk_cash_drawouts_rejected_by_tnt FOREIGN KEY (business_id, rejected_by)
      REFERENCES users (business_id, id),
  DROP FOREIGN KEY fk_cash_drawouts_voided_by,
  ADD CONSTRAINT fk_cash_drawouts_voided_by_tnt FOREIGN KEY (business_id, voided_by)
      REFERENCES users (business_id, id),
  ADD CONSTRAINT fk_cash_drawouts_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);

ALTER TABLE shift_audit_logs
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_sal_business_shift (business_id, shift_id),
  DROP FOREIGN KEY fk_shift_audit_shift,
  ADD CONSTRAINT fk_shift_audit_shift_tnt FOREIGN KEY (business_id, shift_id)
      REFERENCES shifts (business_id, id),
  ADD CONSTRAINT fk_shift_audit_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);

ALTER TABLE shift_denominations
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_sden_business_shift (business_id, shift_id),
  DROP FOREIGN KEY fk_shift_denominations_shift,
  ADD CONSTRAINT fk_shift_denominations_shift_tnt FOREIGN KEY (business_id, shift_id)
      REFERENCES shifts (business_id, id),
  ADD CONSTRAINT fk_shift_denominations_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);

ALTER TABLE shift_expenses
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_sexp_business_shift (business_id, shift_id),
  ADD KEY idx_sexp_business_authorised (business_id, authorised_by),
  DROP FOREIGN KEY fk_shift_expenses_shift,
  ADD CONSTRAINT fk_shift_expenses_shift_tnt FOREIGN KEY (business_id, shift_id)
      REFERENCES shifts (business_id, id),
  DROP FOREIGN KEY fk_shift_expenses_authorised,
  ADD CONSTRAINT fk_shift_expenses_authorised_tnt FOREIGN KEY (business_id, authorised_by)
      REFERENCES users (business_id, id),
  ADD CONSTRAINT fk_shift_expenses_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);

ALTER TABLE shift_notes
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_snote_business_shift (business_id, shift_id),
  ADD KEY idx_snote_business_author (business_id, author_id),
  DROP FOREIGN KEY fk_shift_notes_shift,
  ADD CONSTRAINT fk_shift_notes_shift_tnt FOREIGN KEY (business_id, shift_id)
      REFERENCES shifts (business_id, id),
  DROP FOREIGN KEY fk_shift_notes_author,
  ADD CONSTRAINT fk_shift_notes_author_tnt FOREIGN KEY (business_id, author_id)
      REFERENCES users (business_id, id),
  ADD CONSTRAINT fk_shift_notes_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);
