-- F-08: pos_drafts, pos_draft_lines and sale_items are deliberate shared
-- aggregates. Add the missing vocabulary CHECKs without pretending their
-- subtype-specific nullable columns form independent tables.
--
-- Guard first: abort on an unrecognised, already-stored kind rather than
-- silently rewriting data.

CREATE TEMPORARY TABLE f08_kind_vocabulary_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f08_kind_vocabulary_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f08_kind_vocabulary_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows FROM pos_drafts
   WHERE draft_kind IS NULL
      OR UPPER(TRIM(draft_kind)) NOT IN ('CART', 'SERVICE', 'ORDER')
  UNION ALL
  SELECT COUNT(*) FROM pos_draft_lines
   WHERE line_kind IS NULL
      OR UPPER(TRIM(line_kind)) NOT IN ('ITEM', 'AIRTIME', 'SERVICE', 'DISH', 'CHARGE', 'ROOM')
  UNION ALL
  SELECT COUNT(*) FROM sale_items
   WHERE line_kind IS NULL
      OR UPPER(TRIM(line_kind)) NOT IN ('ITEM', 'AIRTIME', 'SERVICE', 'DISH', 'CHARGE', 'ROOM')
) bad;

DROP TEMPORARY TABLE f08_kind_vocabulary_guard;

ALTER TABLE pos_drafts
  ADD CONSTRAINT chk_f08_pos_drafts_draft_kind CHECK (
      draft_kind IS NOT NULL
      AND UPPER(TRIM(draft_kind)) IN ('CART', 'SERVICE', 'ORDER')
  );

ALTER TABLE pos_draft_lines
  ADD CONSTRAINT chk_f08_pos_draft_lines_line_kind CHECK (
      line_kind IS NOT NULL
      AND UPPER(TRIM(line_kind)) IN ('ITEM', 'AIRTIME', 'SERVICE', 'DISH', 'CHARGE', 'ROOM')
  );

ALTER TABLE sale_items
  ADD CONSTRAINT chk_f08_sale_items_line_kind CHECK (
      line_kind IS NOT NULL
      AND UPPER(TRIM(line_kind)) IN ('ITEM', 'AIRTIME', 'SERVICE', 'DISH', 'CHARGE', 'ROOM')
  );
