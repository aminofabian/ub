-- F-01o (contract): finish tenant scope on the branch-owned settings and counters.
--
-- Bounded backfill from branches, then a zero-offenders guard before contract
-- DDL. Each child gets a tenant-aware branch FK plus its business FK.

CREATE PROCEDURE f01o_backfill_branch_owned_children_business_id()
BEGIN
    DECLARE affected INT DEFAULT 1;

    WHILE affected > 0 DO
        UPDATE branch_grocery_sequences
           SET business_id = (SELECT b.business_id FROM branches b WHERE b.id = branch_grocery_sequences.branch_id)
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;

    SET affected = 1;
    WHILE affected > 0 DO
        UPDATE branch_pos_sequences
           SET business_id = (SELECT b.business_id FROM branches b WHERE b.id = branch_pos_sequences.branch_id)
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;

    SET affected = 1;
    WHILE affected > 0 DO
        UPDATE easytax_branch_settings
           SET business_id = (SELECT b.business_id FROM branches b WHERE b.id = easytax_branch_settings.branch_id)
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;
END;

CALL f01o_backfill_branch_owned_children_business_id();
DROP PROCEDURE f01o_backfill_branch_owned_children_business_id;

CREATE TEMPORARY TABLE f01o_branch_owned_children_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f01o_branch_owned_children_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f01o_branch_owned_children_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows FROM branch_grocery_sequences x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM branch_grocery_sequences x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM branch_grocery_sequences x JOIN branches b ON b.id = x.branch_id
   WHERE NOT (x.business_id <=> b.business_id)
  UNION ALL
  SELECT COUNT(*) FROM branch_pos_sequences x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM branch_pos_sequences x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM branch_pos_sequences x JOIN branches b ON b.id = x.branch_id
   WHERE NOT (x.business_id <=> b.business_id)
  UNION ALL
  SELECT COUNT(*) FROM easytax_branch_settings x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM easytax_branch_settings x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM easytax_branch_settings x JOIN branches b ON b.id = x.branch_id
   WHERE NOT (x.business_id <=> b.business_id)
) bad;

DROP TEMPORARY TABLE f01o_branch_owned_children_guard;

ALTER TABLE branch_grocery_sequences
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_bgs_business_branch (business_id, branch_id),
  DROP FOREIGN KEY fk_bgs_branch,
  ADD CONSTRAINT fk_bgs_branch_tnt FOREIGN KEY (business_id, branch_id)
      REFERENCES branches (business_id, id),
  ADD CONSTRAINT fk_bgs_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);

ALTER TABLE branch_pos_sequences
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_bps_business_branch (business_id, branch_id),
  DROP FOREIGN KEY fk_bps_branch,
  ADD CONSTRAINT fk_bps_branch_tnt FOREIGN KEY (business_id, branch_id)
      REFERENCES branches (business_id, id),
  ADD CONSTRAINT fk_bps_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);

ALTER TABLE easytax_branch_settings
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_easytax_branch_business (business_id, branch_id),
  DROP FOREIGN KEY fk_easytax_branch,
  ADD CONSTRAINT fk_easytax_branch_tnt FOREIGN KEY (business_id, branch_id)
      REFERENCES branches (business_id, id),
  ADD CONSTRAINT fk_easytax_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);
