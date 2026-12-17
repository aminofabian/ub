-- Current buying price is resolved by insertion order (created_at) across suppliers
-- (see SupplyCostDefaultsService: every supply receipt / supplier cost edit).
-- The existing lookup index ends in effective_from; this one supports the latest-added read.
CREATE INDEX idx_buying_prices_latest_added
    ON buying_prices (business_id, item_id, created_at);
