-- F-10 read-only verification. Run against production before any DROP TABLE.
SELECT 'drawout_approval_thresholds' AS candidate, COUNT(*) AS row_count
  FROM drawout_approval_thresholds
UNION ALL
SELECT 'item_tags', COUNT(*) FROM item_tags
UNION ALL
SELECT 'shift_notes', COUNT(*) FROM shift_notes;

SELECT rc.CONSTRAINT_SCHEMA, rc.CONSTRAINT_NAME, rc.TABLE_NAME, rc.REFERENCED_TABLE_NAME
  FROM information_schema.REFERENTIAL_CONSTRAINTS rc
 WHERE rc.REFERENCED_TABLE_SCHEMA = DATABASE()
   AND rc.REFERENCED_TABLE_NAME IN
       ('drawout_approval_thresholds', 'item_tags', 'shift_notes');
