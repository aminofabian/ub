-- F-01s (contract): finish tenant scope for the daily stock-audit line table and
-- the POS-draft audit log. Both parents already have their composite key.
--
-- Backfill from the audit/draft, guard audit/item/draft/user ownership, then
-- replace all four id-only FKs with tenant-aware FKs.

CREATE PROCEDURE f01s_backfill_daily_stock_and_pos_audit_business_id()
BEGIN
    DECLARE affected INT DEFAULT 1;

    WHILE affected > 0 DO
        UPDATE daily_stock_audit_items
           SET business_id = (SELECT a.business_id FROM daily_stock_audits a WHERE a.id = daily_stock_audit_items.audit_id)
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;

    SET affected = 1;
    WHILE affected > 0 DO
        UPDATE pos_draft_audit_log
           SET business_id = (SELECT d.business_id FROM pos_drafts d WHERE d.id = pos_draft_audit_log.draft_id)
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;
END;

CALL f01s_backfill_daily_stock_and_pos_audit_business_id();
DROP PROCEDURE f01s_backfill_daily_stock_and_pos_audit_business_id;

CREATE TEMPORARY TABLE f01s_daily_stock_and_pos_audit_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f01s_daily_stock_and_pos_audit_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f01s_daily_stock_and_pos_audit_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows FROM daily_stock_audit_items x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM daily_stock_audit_items x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM daily_stock_audit_items x JOIN daily_stock_audits a ON a.id = x.audit_id
   WHERE NOT (x.business_id <=> a.business_id)
  UNION ALL
  SELECT COUNT(*) FROM daily_stock_audit_items x JOIN items i ON i.id = x.item_id
   WHERE NOT (x.business_id <=> i.business_id)
  UNION ALL
  SELECT COUNT(*) FROM pos_draft_audit_log x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM pos_draft_audit_log x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM pos_draft_audit_log x JOIN pos_drafts d ON d.id = x.draft_id
   WHERE NOT (x.business_id <=> d.business_id)
  UNION ALL
  SELECT COUNT(*) FROM pos_draft_audit_log x JOIN users u ON u.id = x.user_id
   WHERE NOT (x.business_id <=> u.business_id)
) bad;

DROP TEMPORARY TABLE f01s_daily_stock_and_pos_audit_guard;

-- daily_stock_audits and two older children still use VARCHAR keys. Normalize
-- the whole reference chain before installing the tenant-aware audit/item FKs.
ALTER TABLE daily_stock_audits DROP FOREIGN KEY fk_tntbiz_017_daily_stock_audits;
ALTER TABLE daily_stock_audit_items DROP FOREIGN KEY fk_daily_audit_item_audit;
ALTER TABLE daily_stock_audit_items DROP FOREIGN KEY fk_daily_audit_item_item;
ALTER TABLE stock_take_restock_items DROP FOREIGN KEY fk_tnt_106_fk_restock_daily_audit;
ALTER TABLE stock_take_restock_items DROP FOREIGN KEY fk_tnt_107_fk_restock_item;
ALTER TABLE stock_take_restock_items DROP FOREIGN KEY fk_tnt_108_fk_restock_supplier;
ALTER TABLE stock_take_restock_items DROP FOREIGN KEY fk_tntbiz_068_stock_take_restock_items;
ALTER TABLE stock_take_sessions DROP FOREIGN KEY fk_tnt_110_fk_stock_take_session_daily_audit;

ALTER TABLE daily_stock_audits
  MODIFY COLUMN id CHAR(36) NOT NULL,
  MODIFY COLUMN business_id CHAR(36) NOT NULL;
ALTER TABLE daily_stock_audit_items
  MODIFY COLUMN audit_id CHAR(36) NOT NULL,
  MODIFY COLUMN item_id CHAR(36) NOT NULL;
ALTER TABLE stock_take_restock_items
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  MODIFY COLUMN daily_audit_id CHAR(36) NULL;
ALTER TABLE stock_take_sessions
  MODIFY COLUMN daily_audit_id CHAR(36) NULL;

ALTER TABLE daily_stock_audits
  ADD CONSTRAINT fk_tntbiz_017_daily_stock_audits FOREIGN KEY (business_id) REFERENCES businesses (id);
ALTER TABLE stock_take_restock_items
  ADD CONSTRAINT fk_tnt_107_fk_restock_item FOREIGN KEY (business_id, item_id)
      REFERENCES items (business_id, id),
  ADD CONSTRAINT fk_tnt_108_fk_restock_supplier FOREIGN KEY (business_id, supplier_id)
      REFERENCES suppliers (business_id, id),
  ADD CONSTRAINT fk_tnt_106_fk_restock_daily_audit FOREIGN KEY (business_id, daily_audit_id)
      REFERENCES daily_stock_audits (business_id, id),
  ADD CONSTRAINT fk_tntbiz_068_stock_take_restock_items FOREIGN KEY (business_id)
      REFERENCES businesses (id);
ALTER TABLE stock_take_sessions
  ADD CONSTRAINT fk_tnt_110_fk_stock_take_session_daily_audit FOREIGN KEY (business_id, daily_audit_id)
      REFERENCES daily_stock_audits (business_id, id);

ALTER TABLE daily_stock_audit_items
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_dsai_business_audit (business_id, audit_id),
  ADD KEY idx_dsai_business_item (business_id, item_id),
  ADD CONSTRAINT fk_daily_audit_item_audit_tnt FOREIGN KEY (business_id, audit_id)
      REFERENCES daily_stock_audits (business_id, id),
  ADD CONSTRAINT fk_daily_audit_item_item_tnt FOREIGN KEY (business_id, item_id)
      REFERENCES items (business_id, id),
  ADD CONSTRAINT fk_dsai_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);

ALTER TABLE pos_draft_audit_log
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_pdal_business_draft (business_id, draft_id),
  ADD KEY idx_pdal_business_user (business_id, user_id),
  DROP FOREIGN KEY fk_pdal_draft,
  ADD CONSTRAINT fk_pdal_draft_tnt FOREIGN KEY (business_id, draft_id)
      REFERENCES pos_drafts (business_id, id) ON DELETE CASCADE,
  DROP FOREIGN KEY fk_pdal_user,
  ADD CONSTRAINT fk_pdal_user_tnt FOREIGN KEY (business_id, user_id)
      REFERENCES users (business_id, id),
  ADD CONSTRAINT fk_pdal_business_tnt FOREIGN KEY (business_id) REFERENCES businesses (id);
