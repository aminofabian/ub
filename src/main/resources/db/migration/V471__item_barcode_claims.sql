-- One lock row per (business, barcode). Item writers upsert it before checking that a barcode is free, so two
-- tills saving the same code on two products are serialised instead of both passing the check. See ADR 0067.
-- New, empty table: no backfill, no lock on items.
CREATE TABLE item_barcode_claims (
  business_id CHAR(36)     NOT NULL,
  barcode     VARCHAR(191) NOT NULL,
  created_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (business_id, barcode)
);
