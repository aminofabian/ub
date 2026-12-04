-- Desktop till: amount paid on a supplier bill in the online shop.
-- Supplier payments are recorded online and not copied to the till as payment
-- rows (they carry ledger postings the till does not own); the till keeps the
-- online total here so its supplies list shows paid / part-paid correctly.
-- Always NULL on the cloud. See ADR 0071.
ALTER TABLE supplier_invoices
  ADD COLUMN cloud_amount_paid DECIMAL(14,2) NULL;
