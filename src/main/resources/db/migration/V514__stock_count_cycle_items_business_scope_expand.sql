-- F-01j (expand): stock_count_cycle_items inherit tenant scope from their cycle.
-- Add the key nullable now; StockCountCycle.addItem stamps it from the cycle.
-- V515 backfills and applies the NOT NULL / tenant-FK contract.
ALTER TABLE stock_count_cycle_items
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
