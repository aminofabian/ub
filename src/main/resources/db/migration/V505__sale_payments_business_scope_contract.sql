-- F-01e (contract): finish sale_payments tenant scope.
--
-- Bounded backfill from sales (2,000-row statements until no NULL remains), then
-- refuse contract DDL if a line has no valid business or differs from its sale's
-- business. Replace the id-only sale FK with the tenant-aware composite FK.

CREATE PROCEDURE f01e_backfill_sale_payments_business_id()
BEGIN
    DECLARE affected INT DEFAULT 1;

    WHILE affected > 0 DO
        UPDATE sale_payments
           SET business_id = (
               SELECT s.business_id
                 FROM sales s
                WHERE s.id = sale_payments.sale_id
           )
         WHERE business_id IS NULL
         LIMIT 2000;

        SET affected = ROW_COUNT();
    END WHILE;
END;

CALL f01e_backfill_sale_payments_business_id();
DROP PROCEDURE f01e_backfill_sale_payments_business_id;

CREATE TEMPORARY TABLE f01e_sale_payments_contract_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f01e_sale_payments_contract_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f01e_sale_payments_contract_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows
    FROM sale_payments sp
   WHERE sp.business_id IS NULL
  UNION ALL
  SELECT COUNT(*)
    FROM sale_payments sp
    LEFT JOIN businesses b ON b.id = sp.business_id
   WHERE sp.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*)
    FROM sale_payments sp
    JOIN sales s ON s.id = sp.sale_id
   WHERE NOT (sp.business_id <=> s.business_id)
) bad;

DROP TEMPORARY TABLE f01e_sale_payments_contract_guard;

ALTER TABLE sale_payments
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_sp_business_sale_order (business_id, sale_id, sort_order),
  DROP FOREIGN KEY fk_sp_sale,
  ADD CONSTRAINT fk_sp_sale_tnt FOREIGN KEY (business_id, sale_id)
      REFERENCES sales (business_id, id),
  ADD CONSTRAINT fk_sp_business_tnt FOREIGN KEY (business_id)
      REFERENCES businesses (id);
