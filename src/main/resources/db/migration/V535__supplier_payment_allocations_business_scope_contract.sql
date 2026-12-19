-- F-01t (contract): finish tenant scope for supplier payment allocations.
--
-- Backfill from supplier_payments, guard payment/invoice/business ownership,
-- add the missing supplier_payments(business_id,id) key, and replace both
-- id-only FKs (payment CASCADE, invoice RESTRICT) with tenant-aware FKs.

CREATE PROCEDURE f01t_backfill_supplier_payment_allocations_business_id()
BEGIN
    DECLARE affected INT DEFAULT 1;

    WHILE affected > 0 DO
        UPDATE supplier_payment_allocations
           SET business_id = (
               SELECT p.business_id FROM supplier_payments p
                WHERE p.id = supplier_payment_allocations.supplier_payment_id
           )
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;
END;

CALL f01t_backfill_supplier_payment_allocations_business_id();
DROP PROCEDURE f01t_backfill_supplier_payment_allocations_business_id;

CREATE TEMPORARY TABLE f01t_supplier_payment_allocations_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f01t_supplier_payment_allocations_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f01t_supplier_payment_allocations_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows FROM supplier_payment_allocations x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM supplier_payment_allocations x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM supplier_payment_allocations x JOIN supplier_payments p ON p.id = x.supplier_payment_id
   WHERE NOT (x.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) FROM supplier_payment_allocations x JOIN supplier_invoices i ON i.id = x.supplier_invoice_id
   WHERE NOT (x.business_id <=> i.business_id)
) bad;

DROP TEMPORARY TABLE f01t_supplier_payment_allocations_guard;

ALTER TABLE supplier_payments
  ADD UNIQUE KEY uq_f01t_supplier_payments_bizid (business_id, id);

ALTER TABLE supplier_payment_allocations
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_spa_business_payment (business_id, supplier_payment_id),
  ADD KEY idx_spa_business_invoice (business_id, supplier_invoice_id),
  DROP FOREIGN KEY fk_spa_payment,
  ADD CONSTRAINT fk_spa_payment_tnt FOREIGN KEY (business_id, supplier_payment_id)
      REFERENCES supplier_payments (business_id, id) ON DELETE CASCADE,
  DROP FOREIGN KEY fk_spa_invoice,
  ADD CONSTRAINT fk_spa_invoice_tnt FOREIGN KEY (business_id, supplier_invoice_id)
      REFERENCES supplier_invoices (business_id, id),
  ADD CONSTRAINT fk_spa_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);
