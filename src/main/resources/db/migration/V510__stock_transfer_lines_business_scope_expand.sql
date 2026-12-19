-- F-01h (expand): stock_transfer_lines inherit tenant scope from stock_transfers.
-- Add the key nullable now; the transfer writer stamps it from the transfer.
-- V511 backfills and applies the NOT NULL / tenant-FK contract.
ALTER TABLE stock_transfer_lines
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
