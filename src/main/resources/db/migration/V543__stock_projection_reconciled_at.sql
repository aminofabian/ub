-- F-04: items.current_stock is a disposable business-wide projection rebuilt
-- from active inventory_batches.quantity_remaining by StockProjectionService.
-- The timestamp records the last rebuild of that projection.
ALTER TABLE items
  ADD COLUMN stock_reconciled_at TIMESTAMP(6) NULL AFTER current_stock;
