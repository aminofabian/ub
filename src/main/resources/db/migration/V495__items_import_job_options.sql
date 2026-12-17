-- Item CSV imports: remember the operator's choices with the queued job, as the
-- synchronous /items endpoint already does.
--   on_existing   what to do when a row's SKU belongs to a live item
--   group_by_name fold rows sharing name + category into a variant family
ALTER TABLE import_jobs
  ADD COLUMN on_existing VARCHAR(32) NOT NULL DEFAULT 'FAIL',
  ADD COLUMN group_by_name BOOLEAN NOT NULL DEFAULT FALSE;
