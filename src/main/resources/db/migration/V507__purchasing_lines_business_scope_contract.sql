-- F-01f (contract): finish tenant keys on the four purchasing line tables.
--
-- The bounded backfill runs before any contract DDL. The guard then refuses if
-- any line has no tenant, no valid business, or a business different from its
-- header/item/batch/pack-option/raw-line parent. The contract preserves the
-- existing ON DELETE CASCADE links to each document header and adds the missing
-- parent unique keys needed by the composite FKs.

CREATE PROCEDURE f01f_backfill_purchasing_lines_business_id()
BEGIN
    DECLARE affected INT DEFAULT 1;

    WHILE affected > 0 DO
        UPDATE purchase_order_lines
           SET business_id = (
               SELECT po.business_id
                 FROM purchase_orders po
                WHERE po.id = purchase_order_lines.purchase_order_id
           )
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;

    SET affected = 1;
    WHILE affected > 0 DO
        UPDATE goods_receipt_lines
           SET business_id = (
               SELECT gr.business_id
                 FROM goods_receipts gr
                WHERE gr.id = goods_receipt_lines.goods_receipt_id
           )
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;

    SET affected = 1;
    WHILE affected > 0 DO
        UPDATE supplier_invoice_lines
           SET business_id = (
               SELECT si.business_id
                 FROM supplier_invoices si
                WHERE si.id = supplier_invoice_lines.invoice_id
           )
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;

    SET affected = 1;
    WHILE affected > 0 DO
        UPDATE raw_purchase_lines
           SET business_id = (
               SELECT rps.business_id
                 FROM raw_purchase_sessions rps
                WHERE rps.id = raw_purchase_lines.session_id
           )
         WHERE business_id IS NULL
         LIMIT 2000;
        SET affected = ROW_COUNT();
    END WHILE;
END;

CALL f01f_backfill_purchasing_lines_business_id();
DROP PROCEDURE f01f_backfill_purchasing_lines_business_id;

CREATE TEMPORARY TABLE f01f_purchasing_lines_contract_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f01f_purchasing_lines_contract_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f01f_purchasing_lines_contract_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows FROM purchase_order_lines x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM purchase_order_lines x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM purchase_order_lines x JOIN purchase_orders p ON p.id = x.purchase_order_id
   WHERE NOT (x.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) FROM purchase_order_lines x JOIN items i ON i.id = x.item_id
   WHERE NOT (x.business_id <=> i.business_id)
  UNION ALL
  SELECT COUNT(*) FROM goods_receipt_lines x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM goods_receipt_lines x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM goods_receipt_lines x JOIN goods_receipts gr ON gr.id = x.goods_receipt_id
   WHERE NOT (x.business_id <=> gr.business_id)
  UNION ALL
  SELECT COUNT(*) FROM goods_receipt_lines x JOIN purchase_order_lines p ON p.id = x.purchase_order_line_id
   WHERE NOT (x.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) FROM goods_receipt_lines x JOIN inventory_batches ib ON ib.id = x.inventory_batch_id
   WHERE x.inventory_batch_id IS NOT NULL AND NOT (x.business_id <=> ib.business_id)
  UNION ALL
  SELECT COUNT(*) FROM supplier_invoice_lines x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM supplier_invoice_lines x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM supplier_invoice_lines x JOIN supplier_invoices si ON si.id = x.invoice_id
   WHERE NOT (x.business_id <=> si.business_id)
  UNION ALL
  SELECT COUNT(*) FROM supplier_invoice_lines x JOIN items i ON i.id = x.item_id
   WHERE x.item_id IS NOT NULL AND NOT (x.business_id <=> i.business_id)
  UNION ALL
  SELECT COUNT(*) FROM supplier_invoice_lines x JOIN raw_purchase_lines r ON r.id = x.raw_line_id
   WHERE x.raw_line_id IS NOT NULL AND NOT (x.business_id <=> r.business_id)
  UNION ALL
  SELECT COUNT(*) FROM raw_purchase_lines x WHERE x.business_id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM raw_purchase_lines x LEFT JOIN businesses b ON b.id = x.business_id
   WHERE x.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*) FROM raw_purchase_lines x JOIN raw_purchase_sessions rps ON rps.id = x.session_id
   WHERE NOT (x.business_id <=> rps.business_id)
  UNION ALL
  SELECT COUNT(*) FROM raw_purchase_lines x JOIN items i ON i.id = x.suggested_item_id
   WHERE x.suggested_item_id IS NOT NULL AND NOT (x.business_id <=> i.business_id)
  UNION ALL
  SELECT COUNT(*) FROM raw_purchase_lines x JOIN items i ON i.id = x.posted_item_id
   WHERE x.posted_item_id IS NOT NULL AND NOT (x.business_id <=> i.business_id)
  UNION ALL
  SELECT COUNT(*) FROM raw_purchase_lines x JOIN item_pack_options p ON p.id = x.pack_option_id
   WHERE x.pack_option_id IS NOT NULL AND NOT (x.business_id <=> p.business_id)
  UNION ALL
  SELECT COUNT(*) FROM raw_purchase_lines x JOIN inventory_batches ib ON ib.id = x.inventory_batch_id
   WHERE x.inventory_batch_id IS NOT NULL AND NOT (x.business_id <=> ib.business_id)
) bad;

DROP TEMPORARY TABLE f01f_purchasing_lines_contract_guard;

-- Referenced parents that did not yet have the composite-FK target key.
ALTER TABLE item_pack_options
  ADD UNIQUE KEY uq_f01f_item_pack_options_bizid (business_id, id);
ALTER TABLE supplier_invoices
  ADD UNIQUE KEY uq_f01f_supplier_invoices_bizid (business_id, id);

ALTER TABLE purchase_order_lines
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD UNIQUE KEY uq_f01f_purchase_order_lines_bizid (business_id, id),
  ADD KEY idx_pol_business_po (business_id, purchase_order_id),
  ADD KEY idx_pol_business_item (business_id, item_id),
  DROP FOREIGN KEY fk_pol_po,
  ADD CONSTRAINT fk_pol_po_tnt FOREIGN KEY (business_id, purchase_order_id)
      REFERENCES purchase_orders (business_id, id) ON DELETE CASCADE,
  DROP FOREIGN KEY fk_pol_item,
  ADD CONSTRAINT fk_pol_item_tnt FOREIGN KEY (business_id, item_id)
      REFERENCES items (business_id, id),
  ADD CONSTRAINT fk_pol_business FOREIGN KEY (business_id) REFERENCES businesses (id);

ALTER TABLE raw_purchase_lines
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD UNIQUE KEY uq_f01f_raw_purchase_lines_bizid (business_id, id),
  ADD KEY idx_rpl_business_session (business_id, session_id),
  ADD KEY idx_rpl_business_suggested (business_id, suggested_item_id),
  ADD KEY idx_rpl_business_posted (business_id, posted_item_id),
  ADD KEY idx_rpl_business_pack (business_id, pack_option_id),
  ADD KEY idx_rpl_business_inventory_batch (business_id, inventory_batch_id),
  DROP FOREIGN KEY fk_rpl_session,
  ADD CONSTRAINT fk_rpl_session_tnt FOREIGN KEY (business_id, session_id)
      REFERENCES raw_purchase_sessions (business_id, id) ON DELETE CASCADE,
  DROP FOREIGN KEY fk_rpl_suggested_item,
  ADD CONSTRAINT fk_rpl_suggested_item_tnt FOREIGN KEY (business_id, suggested_item_id)
      REFERENCES items (business_id, id),
  DROP FOREIGN KEY fk_rpl_posted_item,
  ADD CONSTRAINT fk_rpl_posted_item_tnt FOREIGN KEY (business_id, posted_item_id)
      REFERENCES items (business_id, id),
  DROP FOREIGN KEY fk_rpl_pack_option,
  ADD CONSTRAINT fk_rpl_pack_option_tnt FOREIGN KEY (business_id, pack_option_id)
      REFERENCES item_pack_options (business_id, id),
  DROP FOREIGN KEY fk_rpl_inventory_batch,
  ADD CONSTRAINT fk_rpl_inventory_batch_tnt FOREIGN KEY (business_id, inventory_batch_id)
      REFERENCES inventory_batches (business_id, id),
  ADD CONSTRAINT fk_rpl_business FOREIGN KEY (business_id) REFERENCES businesses (id);

ALTER TABLE goods_receipt_lines
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_grnl_business_grn (business_id, goods_receipt_id),
  ADD KEY idx_grnl_business_pol (business_id, purchase_order_line_id),
  ADD KEY idx_grnl_business_batch (business_id, inventory_batch_id),
  DROP FOREIGN KEY fk_grnl_grn,
  ADD CONSTRAINT fk_grnl_grn_tnt FOREIGN KEY (business_id, goods_receipt_id)
      REFERENCES goods_receipts (business_id, id) ON DELETE CASCADE,
  DROP FOREIGN KEY fk_grnl_pol,
  ADD CONSTRAINT fk_grnl_pol_tnt FOREIGN KEY (business_id, purchase_order_line_id)
      REFERENCES purchase_order_lines (business_id, id),
  DROP FOREIGN KEY fk_grnl_batch,
  ADD CONSTRAINT fk_grnl_batch_tnt FOREIGN KEY (business_id, inventory_batch_id)
      REFERENCES inventory_batches (business_id, id),
  ADD CONSTRAINT fk_grnl_business FOREIGN KEY (business_id) REFERENCES businesses (id);

ALTER TABLE supplier_invoice_lines
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_sil_business_invoice (business_id, invoice_id),
  ADD KEY idx_sil_business_item (business_id, item_id),
  ADD KEY idx_sil_business_raw_line (business_id, raw_line_id),
  DROP FOREIGN KEY fk_sil_invoice,
  ADD CONSTRAINT fk_sil_invoice_tnt FOREIGN KEY (business_id, invoice_id)
      REFERENCES supplier_invoices (business_id, id) ON DELETE CASCADE,
  DROP FOREIGN KEY fk_sil_item,
  ADD CONSTRAINT fk_sil_item_tnt FOREIGN KEY (business_id, item_id)
      REFERENCES items (business_id, id),
  DROP FOREIGN KEY fk_sil_raw_line,
  ADD CONSTRAINT fk_sil_raw_line_tnt FOREIGN KEY (business_id, raw_line_id)
      REFERENCES raw_purchase_lines (business_id, id),
  ADD CONSTRAINT fk_sil_business FOREIGN KEY (business_id) REFERENCES businesses (id);
