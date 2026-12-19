-- F-01k (expand): grocery_draft_audit_log and grocery_invoice_lines inherit
-- tenant scope from their draft/invoice. Add the keys nullable now; all writers
-- stamp them from the owning document. V517 backfills and contracts.
ALTER TABLE grocery_draft_audit_log
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
ALTER TABLE grocery_invoice_lines
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
