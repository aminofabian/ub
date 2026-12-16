-- Store rooms are per branch.
--
-- The register used to be one list for the whole business: two branches sharing
-- it meant a row and its movement history mixed both rooms. Give each row a
-- branch and make the barcode unique inside that branch's room.
--
-- Existing rows cannot know for sure which room they came from. Their latest
-- movement is the best signal: use that branch. Anything with no recorded
-- movement branch falls back to the business's default branch (the same
-- first-by-name branch the server resolves). A business with no live branch keeps
-- branch_id NULL until one is created; its store room cannot be opened then.
--
-- Mode, approval threshold and separation-of-duties stay business-wide for now.

ALTER TABLE store_items
  ADD COLUMN branch_id CHAR(36) NULL AFTER business_id,
  ADD INDEX idx_store_items_business_branch_name (business_id, branch_id, name),
  ADD CONSTRAINT fk_store_items_branch
      FOREIGN KEY (branch_id) REFERENCES branches (id) ON DELETE SET NULL;

ALTER TABLE store_items
  DROP INDEX uq_store_items_business_barcode,
  ADD UNIQUE INDEX uq_store_items_branch_barcode (business_id, branch_id, barcode);

UPDATE store_items si
JOIN (
  SELECT store_item_id, branch_id
  FROM (
    SELECT m.store_item_id,
           m.branch_id,
           ROW_NUMBER() OVER (
               PARTITION BY m.store_item_id
               ORDER BY m.created_at DESC, m.id DESC
           ) AS rn
    FROM store_room_movements m
    WHERE m.store_item_id IS NOT NULL
      AND m.branch_id IS NOT NULL
  ) ranked
  WHERE rn = 1
) latest ON latest.store_item_id = si.id
SET si.branch_id = latest.branch_id
WHERE si.branch_id IS NULL;

UPDATE store_items si
JOIN (
  SELECT business_id, id
  FROM (
    SELECT b.business_id,
           b.id,
           ROW_NUMBER() OVER (PARTITION BY b.business_id ORDER BY b.name ASC, b.id ASC) AS rn
    FROM branches b
    WHERE b.deleted_at IS NULL
  ) ranked
  WHERE rn = 1
) d ON d.business_id = si.business_id
SET si.branch_id = d.id
WHERE si.branch_id IS NULL;

-- Old standalone movements had no branch. Put them in the room they were logged
-- against (through their row) or, failing that, the default branch.
UPDATE store_room_movements m
LEFT JOIN store_items si ON si.id = m.store_item_id
JOIN (
  SELECT business_id, id
  FROM (
    SELECT b.business_id,
           b.id,
           ROW_NUMBER() OVER (PARTITION BY b.business_id ORDER BY b.name ASC, b.id ASC) AS rn
    FROM branches b
    WHERE b.deleted_at IS NULL
  ) ranked
  WHERE rn = 1
) d ON d.business_id = m.business_id
SET m.branch_id = COALESCE(si.branch_id, d.id)
WHERE m.branch_id IS NULL;
