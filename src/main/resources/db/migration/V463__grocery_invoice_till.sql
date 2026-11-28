-- A delivery bill belongs to the till that sent it. Another till's shift does not wait on it.

ALTER TABLE grocery_invoices
  ADD COLUMN till_device_key VARCHAR(64) NULL;

CREATE INDEX idx_grocery_invoices_till_remote
  ON grocery_invoices (business_id, branch_id, till_device_key, is_remote, status);
