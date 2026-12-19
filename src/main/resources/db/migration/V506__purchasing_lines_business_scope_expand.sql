-- F-01f (expand): the purchasing document lines inherit tenant scope from their
-- headers. Add the key nullable now; all purchase/receipt/invoice writers stamp
-- it from the owning document. V507 backfills and adds the tenant-aware FKs.
ALTER TABLE purchase_order_lines
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
ALTER TABLE goods_receipt_lines
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
ALTER TABLE supplier_invoice_lines
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
ALTER TABLE raw_purchase_lines
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
