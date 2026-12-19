-- F-01d (contract): finish journal_lines tenant scope.
--
-- Runs the bounded backfill itself (2,000-row statements until no NULL remains),
-- then refuses any contract DDL unless every line has a valid business, the same
-- business as its entry, and the same business as its ledger account.
-- The existing ON DELETE CASCADE from journal_entries is preserved.

CREATE PROCEDURE f01d_backfill_journal_lines_business_id()
BEGIN
    DECLARE affected INT DEFAULT 1;

    WHILE affected > 0 DO
        UPDATE journal_lines
           SET business_id = (
               SELECT je.business_id
                 FROM journal_entries je
                WHERE je.id = journal_lines.journal_entry_id
           )
         WHERE business_id IS NULL
         LIMIT 2000;

        SET affected = ROW_COUNT();
    END WHILE;
END;

CALL f01d_backfill_journal_lines_business_id();
DROP PROCEDURE f01d_backfill_journal_lines_business_id;

CREATE TEMPORARY TABLE f01d_journal_lines_contract_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f01d_journal_lines_contract_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f01d_journal_lines_contract_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows
    FROM journal_lines jl
   WHERE jl.business_id IS NULL
  UNION ALL
  SELECT COUNT(*)
    FROM journal_lines jl
    LEFT JOIN businesses b ON b.id = jl.business_id
   WHERE jl.business_id IS NOT NULL AND b.id IS NULL
  UNION ALL
  SELECT COUNT(*)
    FROM journal_lines jl
    JOIN journal_entries je ON je.id = jl.journal_entry_id
   WHERE NOT (jl.business_id <=> je.business_id)
  UNION ALL
  SELECT COUNT(*)
    FROM journal_lines jl
    JOIN ledger_accounts la ON la.id = jl.ledger_account_id
   WHERE NOT (jl.business_id <=> la.business_id)
) bad;

DROP TEMPORARY TABLE f01d_journal_lines_contract_guard;

ALTER TABLE journal_lines
  MODIFY COLUMN business_id CHAR(36) NOT NULL,
  ADD KEY idx_jl_business_entry (business_id, journal_entry_id),
  ADD KEY idx_jl_business_account (business_id, ledger_account_id),
  DROP FOREIGN KEY fk_journal_lines_entry,
  ADD CONSTRAINT fk_jl_entry_tnt FOREIGN KEY (business_id, journal_entry_id)
      REFERENCES journal_entries (business_id, id) ON DELETE CASCADE,
  DROP FOREIGN KEY fk_journal_lines_account,
  ADD CONSTRAINT fk_jl_account_tnt FOREIGN KEY (business_id, ledger_account_id)
      REFERENCES ledger_accounts (business_id, id),
  ADD CONSTRAINT fk_jl_business_tnt FOREIGN KEY (business_id)
      REFERENCES businesses (id);
