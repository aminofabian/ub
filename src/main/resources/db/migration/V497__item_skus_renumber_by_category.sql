-- V497: an item's SKU is the category prefix plus a number starting at 0001
-- (CAKES-0001, CAKES-0002, ...). The number is per business and per prefix; brands,
-- sizes, variant names, barcodes and import ids no longer appear in a generated SKU.
-- Every live item is renumbered here, including manually entered and imported SKUs.
-- The order is creation order (a parent before its variants on the same timestamp).
-- Soft-deleted rows keep their tombstone SKU unless it would collide with a new one.

CREATE TEMPORARY TABLE tmp_item_sku_renumber_497 (
    item_id       CHAR(36)     NOT NULL PRIMARY KEY,
    business_id   CHAR(36)     NOT NULL,
    new_sku       VARCHAR(191) NOT NULL,
    KEY idx_tmp_item_sku_renumber_497 (business_id, new_sku)
);

INSERT INTO tmp_item_sku_renumber_497 (item_id, business_id, new_sku)
SELECT numbered.id,
       numbered.business_id,
       CONCAT(numbered.prefix, '-',
              CASE WHEN numbered.rn < 10000
                   THEN LPAD(numbered.rn, 4, '0')
                   ELSE CAST(numbered.rn AS CHAR)
              END)
FROM (
    SELECT x.id,
           x.business_id,
           x.prefix,
           ROW_NUMBER() OVER (
               PARTITION BY x.business_id, x.prefix
               ORDER BY x.created_at ASC, (x.variant_of_item_id IS NOT NULL) ASC, x.id ASC
           ) AS rn
    FROM (
        SELECT i.id,
               i.business_id,
               i.created_at,
               i.variant_of_item_id,
               CASE
                   WHEN c.id IS NULL OR c.slug IS NULL OR TRIM(c.slug) = '' THEN 'SKU'
                   WHEN CHAR_LENGTH(UPPER(REGEXP_REPLACE(c.slug, '[^A-Za-z0-9]', ''))) < 3
                       THEN CONCAT('CAT', UPPER(REGEXP_REPLACE(c.slug, '[^A-Za-z0-9]', '')))
                   ELSE LEFT(UPPER(REGEXP_REPLACE(c.slug, '[^A-Za-z0-9]', '')), 6)
               END AS prefix
        FROM items i
        LEFT JOIN categories c
               ON c.id = i.category_id AND c.business_id = i.business_id
        WHERE i.deleted_at IS NULL
    ) x
) numbered;

-- Soft-deleted rows use the tombstone SKU convention (the current soft delete already
-- does this). Clearing their old SKUs also keeps them out of the sequence scan: a
-- deleted CAKES-7777 must not make the next live item CAKES-7778.
UPDATE items
SET sku = CONCAT('del-', id)
WHERE deleted_at IS NOT NULL;

-- Two steps so an old SKU that is another row's new SKU (e.g. CAKES-0001) cannot hit
-- the unique key during the update.
UPDATE items i
JOIN tmp_item_sku_renumber_497 t ON t.item_id = i.id
SET i.sku = CONCAT('__sku_renumber_497__', i.id);

UPDATE items i
JOIN tmp_item_sku_renumber_497 t ON t.item_id = i.id
SET i.sku = t.new_sku;

DROP TEMPORARY TABLE tmp_item_sku_renumber_497;
