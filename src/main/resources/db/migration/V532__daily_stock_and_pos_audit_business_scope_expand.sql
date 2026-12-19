-- F-01s (expand): daily_stock_audit_items and pos_draft_audit_log inherit tenant
-- scope from their audit/draft. Add nullable keys now; V533 backfills/contracts.
ALTER TABLE daily_stock_audit_items
  ADD COLUMN business_id CHAR(36) NULL;
ALTER TABLE pos_draft_audit_log
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
