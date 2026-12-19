-- F-01n (expand): stock_take_line_batches inherit tenant scope from their line.
-- Add the key nullable now; all three creation sites stamp it from the line.
-- V523 backfills and applies the NOT NULL / tenant-FK contract.
ALTER TABLE stock_take_line_batches
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
