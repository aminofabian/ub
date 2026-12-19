-- F-01c: bounded, resumable backfill for sale_items.business_id after V500.
--
-- Run this on the primary AFTER V500 is applied and BEFORE the later contract
-- migration sets NOT NULL and adds the tenant-aware foreign keys. It updates at
-- most 2,000 rows per statement, commits each batch (autocommit), and stops when
-- no NULL business_id remains. Re-running after an interruption is safe: rows
-- already filled are never touched.
--
-- Usage (let mysql prompt for the password; do not put it in a file):
--   mysql --default-character-set=utf8mb4 -h HOST -u USER -p DB < backend/scripts/backfill_sale_items_business_id.sql
--
-- A non-zero remaining count means the backfill did not complete: do not run the
-- contract migration. Check that every sale_items.sale_id resolves to sales.id
-- before re-running.

DELIMITER //

DROP PROCEDURE IF EXISTS f01c_backfill_sale_items_business_id //
CREATE PROCEDURE f01c_backfill_sale_items_business_id()
BEGIN
    DECLARE affected INT DEFAULT 1;

    WHILE affected > 0 DO
        UPDATE sale_items
           SET business_id = (
               SELECT s.business_id
                 FROM sales s
                WHERE s.id = sale_items.sale_id
           )
         WHERE business_id IS NULL
         LIMIT 2000;

        SET affected = ROW_COUNT();
    END WHILE;
END //

DELIMITER ;

CALL f01c_backfill_sale_items_business_id();
DROP PROCEDURE IF EXISTS f01c_backfill_sale_items_business_id;

SELECT COUNT(*) AS sale_items_without_business_id
  FROM sale_items
 WHERE business_id IS NULL;
