-- F-06: daily movement/GL reconciliation stamps each credit account.
ALTER TABLE credit_accounts
  ADD COLUMN balances_reconciled_at TIMESTAMP(6) NULL AFTER last_activity_at;
