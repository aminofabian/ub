-- F-01o (expand): branch_grocery_sequences, branch_pos_sequences and
-- easytax_branch_settings are owned by a branch (tenant = branch.business_id).
-- Add the keys nullable now; V525 backfills and contracts. The two allocators
-- derive business_id on first use from BranchRepository.
ALTER TABLE branch_grocery_sequences
  ADD COLUMN business_id CHAR(36) NULL;
ALTER TABLE branch_pos_sequences
  ADD COLUMN business_id CHAR(36) NULL;
ALTER TABLE easytax_branch_settings
  ADD COLUMN business_id CHAR(36) NULL;
