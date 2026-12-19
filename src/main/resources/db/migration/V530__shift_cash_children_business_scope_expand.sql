-- F-01r (expand): cash_drawer_movements, cash_drawouts, shift_audit_logs,
-- shift_denominations, shift_expenses and shift_notes inherit tenant scope
-- from shifts. Add the keys nullable now; V531 backfills and contracts.
ALTER TABLE cash_drawer_movements
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
ALTER TABLE cash_drawouts
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
ALTER TABLE shift_audit_logs
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
ALTER TABLE shift_denominations
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
ALTER TABLE shift_expenses
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
ALTER TABLE shift_notes
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
