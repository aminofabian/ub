-- F-01k (contract): finish grocery_draft_audit_log and grocery_invoice_lines.
--
-- Bounded backfill from grocery_drafts and grocery_invoices, then a guard before
-- contract DDL. This also adds the missing parent composite keys for drafts,
-- invoices and users, and makes the audit log + invoice line FKs tenant-aware.

CREATE PROCEDURE f01k_backfill_grocery_children_business_id()
BEGIN
    DECLARE affected INT DEFAULT 1;

    WHILE affected > 0 DO
        UPDATE grocery_draft_audit_log
           SET business_id = (
               SELECT gd.business_id
                 FROM grocery_drafts gd
                WHERE gd.id = grocery_draft_audit_log.draft_id
           )
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;

    SET affected = 1;
    WHILE affected > 0 DO
        UPDATE grocery_invoice_lines
           SET business_id = (
               SELECT gi.business_id
                 FROM grocery_invoices gi
                WHERE gi.id = grocery_invoice_lines.invoice_id
           )
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;
END;

CALL f01k_backfill_grocery_children_business_id();
DROP PROCEDURE f01k_backfill_grocery_children_business_id;

CREATE TEMPORARY TABLE f01k_grocery_children_contract_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f01k_grocery_children_contract_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f01k_grocery_children_contract_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows FROM grocery_draft_audit_log x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM grocery_draft_audit_log x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM grocery_draft_audit_log x JOIN grocery_drafts gd ON gd.id = x.draft_id
   WHERE NOT (x.business_id <=> gd.business_id)
  UNION ALL
  SELECT COUNT(*) FROM grocery_draft_audit_log x JOIN users u ON u.id = x.user_id
   WHERE NOT (x.business_id <=> u.business_id)
  UNION ALL
  SELECT COUNT(*) FROM grocery_invoice_lines x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM grocery_invoice_lines x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM grocery_invoice_lines x JOIN grocery_invoices gi ON gi.id = x.invoice_id
   WHERE NOT (x.business_id <=> gi.business_id)
  UNION ALL
  SELECT COUNT(*) FROM grocery_invoice_lines x JOIN items i ON i.id = x.item_id
   WHERE NOT (x.business_id <=> i.business_id)
) bad;

DROP TEMPORARY TABLE f01k_grocery_children_contract_guard;

ALTER TABLE grocery_drafts
  ADD UNIQUE KEY uq_f01k_grocery_drafts_bizid (business_id, id);
ALTER TABLE grocery_invoices
  ADD UNIQUE KEY uq_f01k_grocery_invoices_bizid (business_id, id);
ALTER TABLE users
  ADD UNIQUE KEY uq_f01k_users_bizid (business_id, id);

ALTER TABLE grocery_draft_audit_log
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_gdal_business_draft (business_id, draft_id, created_at),
  ADD KEY idx_gdal_business_user (business_id, user_id),
  DROP FOREIGN KEY fk_gdal_draft,
  ADD CONSTRAINT fk_gdal_draft_tnt FOREIGN KEY (business_id, draft_id)
      REFERENCES grocery_drafts (business_id, id) ON DELETE CASCADE,
  DROP FOREIGN KEY fk_gdal_user,
  ADD CONSTRAINT fk_gdal_user_tnt FOREIGN KEY (business_id, user_id)
      REFERENCES users (business_id, id),
  ADD CONSTRAINT fk_gdal_business_tnt FOREIGN KEY (business_id)
      REFERENCES businesses (id);

ALTER TABLE grocery_invoice_lines
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_gil_business_invoice (business_id, invoice_id),
  ADD KEY idx_gil_business_item (business_id, item_id),
  DROP FOREIGN KEY fk_gil_invoice,
  ADD CONSTRAINT fk_gil_invoice_tnt FOREIGN KEY (business_id, invoice_id)
      REFERENCES grocery_invoices (business_id, id) ON DELETE CASCADE,
  DROP FOREIGN KEY fk_gil_item,
  ADD CONSTRAINT fk_gil_item_tnt FOREIGN KEY (business_id, item_id)
      REFERENCES items (business_id, id),
  ADD CONSTRAINT fk_gil_business_tnt FOREIGN KEY (business_id)
      REFERENCES businesses (id);
