-- F-01i (expand): stock_take_lines inherit tenant scope from their session.
-- Add the key nullable now; all four StockTakeLine writers stamp it from the
-- persisted session. V513 backfills and applies the NOT NULL / FK contract.
ALTER TABLE stock_take_lines
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
