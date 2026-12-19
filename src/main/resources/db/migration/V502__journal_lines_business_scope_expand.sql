-- F-01d (expand): journal_lines inherits tenant scope from journal_entries.
-- Add the key nullable now; the posting port stamps every new line from its
-- entry. V503 performs the bounded backfill, then the NOT NULL / FK contract.
ALTER TABLE journal_lines
  ADD COLUMN business_id CHAR(36) NULL AFTER id;
