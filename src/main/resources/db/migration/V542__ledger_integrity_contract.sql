-- F-02: journal history becomes append-only and source-idempotent.
--
-- A preflight aborts on existing duplicate source journals, unbalanced entries,
-- entries without lines, or invalid line amounts. It does not choose a winner or
-- delete anything. Run backend/scripts/diagnose_journal_integrity.sql first.

CREATE TEMPORARY TABLE f02_ledger_guard (
  offending_rows BIGINT NOT NULL,
  CONSTRAINT f02_ledger_guard_zero CHECK (offending_rows = 0)
);

INSERT INTO f02_ledger_guard (offending_rows)
SELECT COALESCE(SUM(bad.bad_rows), 0)
FROM (
  SELECT COUNT(*) AS bad_rows
    FROM (SELECT 1 FROM journal_entries
           GROUP BY business_id, source_type, source_id
          HAVING COUNT(*) > 1) d
  UNION ALL
  SELECT COUNT(*)
    FROM (SELECT je.id
            FROM journal_entries je
            LEFT JOIN journal_lines jl ON jl.journal_entry_id = je.id
           GROUP BY je.id
          HAVING COUNT(jl.id) = 0
              OR COALESCE(SUM(jl.debit), 0) <> COALESCE(SUM(jl.credit), 0)) u
  UNION ALL
  SELECT COUNT(*) FROM journal_lines
   WHERE debit < 0
      OR credit < 0
      OR NOT ((debit > 0 AND credit = 0) OR (credit > 0 AND debit = 0))
) bad;

DROP TEMPORARY TABLE f02_ledger_guard;

ALTER TABLE journal_entries
  ADD COLUMN revision INT NOT NULL DEFAULT 1 AFTER source_id,
  ADD COLUMN reversal_of_id CHAR(36) NULL AFTER revision;

ALTER TABLE journal_entries
  ADD UNIQUE KEY uq_f02_journal_entries_source_revision (business_id, source_type, source_id, revision),
  ADD KEY idx_f02_journal_entries_business_reversal (business_id, reversal_of_id),
  ADD CONSTRAINT fk_f02_journal_entries_reversal FOREIGN KEY (business_id, reversal_of_id)
      REFERENCES journal_entries (business_id, id),
  ADD CONSTRAINT chk_f02_journal_entries_revision CHECK (revision >= 1),
  ADD CONSTRAINT chk_f02_journal_entries_reversal_not_self CHECK (reversal_of_id IS NULL OR reversal_of_id <> id);

ALTER TABLE journal_lines
  ADD CONSTRAINT chk_f02_journal_lines_debit_nonneg CHECK (debit >= 0),
  ADD CONSTRAINT chk_f02_journal_lines_credit_nonneg CHECK (credit >= 0),
  ADD CONSTRAINT chk_f02_journal_lines_one_side CHECK (
      (debit > 0 AND credit = 0) OR (credit > 0 AND debit = 0)
  );

-- Posted journal rows are immutable. Corrections must be reversals, never
-- updates or deletes of history. Test schemas generated without Flyway simply
-- do not have these guards.
CREATE TRIGGER trg_f02_journal_entries_bu
BEFORE UPDATE ON journal_entries
FOR EACH ROW
SIGNAL SQLSTATE '45000'
  SET MESSAGE_TEXT = 'Posted journal entries are immutable; post a reversal';

CREATE TRIGGER trg_f02_journal_entries_bd
BEFORE DELETE ON journal_entries
FOR EACH ROW
SIGNAL SQLSTATE '45000'
  SET MESSAGE_TEXT = 'Posted journal entries are immutable; post a reversal';

CREATE TRIGGER trg_f02_journal_lines_bu
BEFORE UPDATE ON journal_lines
FOR EACH ROW
SIGNAL SQLSTATE '45000'
  SET MESSAGE_TEXT = 'Posted journal lines are immutable; post a reversal';

CREATE TRIGGER trg_f02_journal_lines_bd
BEFORE DELETE ON journal_lines
FOR EACH ROW
SIGNAL SQLSTATE '45000'
  SET MESSAGE_TEXT = 'Posted journal lines are immutable; post a reversal';
