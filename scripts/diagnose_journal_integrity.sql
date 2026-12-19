-- Read-only production diagnostic before V542 (F-02).
-- V542 aborts with error 4025 when any of these queries returns rows.
-- Resolve findings explicitly; do not delete or pick the "oldest" journal.

-- 1. Duplicate journal source keys. Each source must have one revision-1 entry
-- until an explicit replacement/repeated-event revision is created.
SELECT 'duplicate_source' AS finding,
       business_id, source_type, source_id, COUNT(*) AS copies,
       GROUP_CONCAT(id ORDER BY created_at, id) AS journal_ids
  FROM journal_entries
 GROUP BY business_id, source_type, source_id
HAVING COUNT(*) > 1
 ORDER BY business_id, source_type, source_id;

-- 2. Entries with no lines or where debits != credits. These cannot be fixed by
-- an unchecked UPDATE: record a reversal (or a documented manual adjustment).
SELECT 'unbalanced_entry' AS finding,
       je.business_id, je.id AS journal_id, je.entry_date, je.source_type,
       je.source_id, COUNT(jl.id) AS line_count,
       COALESCE(SUM(jl.debit), 0) AS total_debit,
       COALESCE(SUM(jl.credit), 0) AS total_credit
  FROM journal_entries je
  LEFT JOIN journal_lines jl ON jl.journal_entry_id = je.id
 GROUP BY je.id, je.business_id, je.entry_date, je.source_type, je.source_id
HAVING COUNT(jl.id) = 0
    OR COALESCE(SUM(jl.debit), 0) <> COALESCE(SUM(jl.credit), 0)
 ORDER BY je.business_id, je.entry_date, je.id;

-- 3. Lines V542's CHECK constraints will reject.
SELECT 'invalid_line' AS finding,
       jl.business_id, jl.journal_entry_id, jl.id AS line_id,
       jl.debit, jl.credit
  FROM journal_lines jl
 WHERE jl.debit < 0
    OR jl.credit < 0
    OR NOT ((jl.debit > 0 AND jl.credit = 0) OR (jl.credit > 0 AND jl.debit = 0))
 ORDER BY jl.business_id, jl.journal_entry_id, jl.id;
