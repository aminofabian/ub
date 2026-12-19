-- F-01g (contract): finish tenant scope on refund_lines and refund_payments.
--
-- Bounded backfill from refunds, then a zero-offenders guard before any contract
-- DDL. This slice also adds the two parent composite keys that did not exist,
-- because refund_lines references both refunds and sale_items.

CREATE PROCEDURE f01g_backfill_refund_children_business_id()
BEGIN
    DECLARE affected INT DEFAULT 1;

    WHILE affected > 0 DO
        UPDATE refund_lines
           SET business_id = (
               SELECT r.business_id
                 FROM refunds r
                WHERE r.id = refund_lines.refund_id
           )
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;

    SET affected = 1;
    WHILE affected > 0 DO
        UPDATE refund_payments
           SET business_id = (
               SELECT r.business_id
                 FROM refunds r
                WHERE r.id = refund_payments.refund_id
           )
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;
END;

CALL f01g_backfill_refund_children_business_id();
DROP PROCEDURE f01g_backfill_refund_children_business_id;

CREATE TEMPORARY TABLE f01g_refund_children_contract_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f01g_refund_children_contract_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f01g_refund_children_contract_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows FROM refund_lines x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM refund_lines x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM refund_lines x JOIN refunds r ON r.id = x.refund_id
   WHERE NOT (x.business_id <=> r.business_id)
  UNION ALL
  SELECT COUNT(*) FROM refund_lines x JOIN sale_items si ON si.id = x.sale_item_id
   WHERE NOT (x.business_id <=> si.business_id)
  UNION ALL
  SELECT COUNT(*) FROM refund_payments x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM refund_payments x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM refund_payments x JOIN refunds r ON r.id = x.refund_id
   WHERE NOT (x.business_id <=> r.business_id)
) bad;

DROP TEMPORARY TABLE f01g_refund_children_contract_guard;

ALTER TABLE refunds
  ADD UNIQUE KEY uq_f01g_refunds_bizid (business_id, id);
ALTER TABLE sale_items
  ADD UNIQUE KEY uq_f01g_sale_items_bizid (business_id, id);

ALTER TABLE refund_lines
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_rl_business_refund (business_id, refund_id),
  ADD KEY idx_rl_business_sale_item (business_id, sale_item_id),
  DROP FOREIGN KEY fk_rl_refund,
  ADD CONSTRAINT fk_rl_refund_tnt FOREIGN KEY (business_id, refund_id)
      REFERENCES refunds (business_id, id),
  DROP FOREIGN KEY fk_rl_sale_item,
  ADD CONSTRAINT fk_rl_sale_item_tnt FOREIGN KEY (business_id, sale_item_id)
      REFERENCES sale_items (business_id, id),
  ADD CONSTRAINT fk_rl_business_tnt FOREIGN KEY (business_id)
      REFERENCES businesses (id);

ALTER TABLE refund_payments
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_rp_business_refund_order (business_id, refund_id, sort_order),
  DROP FOREIGN KEY fk_rp_refund,
  ADD CONSTRAINT fk_rp_refund_tnt FOREIGN KEY (business_id, refund_id)
      REFERENCES refunds (business_id, id),
  ADD CONSTRAINT fk_rp_business_tnt FOREIGN KEY (business_id)
      REFERENCES businesses (id);
