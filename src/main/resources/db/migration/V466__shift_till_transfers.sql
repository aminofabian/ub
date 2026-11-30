-- A cashier whose till lost power moves their open shift to another device
-- (POST /api/v1/shifts/{id}/transfer). Each move is kept here so sales the old till
-- queued offline, and replays later with its own till id, still land on that shift.
CREATE TABLE shift_till_transfers (
  id              VARCHAR(36)  NOT NULL PRIMARY KEY,
  business_id     VARCHAR(36)  NOT NULL,
  branch_id       VARCHAR(36)  NOT NULL,
  shift_id        VARCHAR(36)  NOT NULL,
  from_till_key   VARCHAR(64)  NOT NULL,
  to_till_key     VARCHAR(64)  NOT NULL,
  transferred_by  VARCHAR(36)  NOT NULL,
  transferred_at  TIMESTAMP(6) NOT NULL,
  KEY idx_shift_till_transfers_from (business_id, branch_id, from_till_key, transferred_at),
  KEY idx_shift_till_transfers_shift (shift_id),
  CONSTRAINT fk_shift_till_transfers_business FOREIGN KEY (business_id) REFERENCES businesses(id),
  CONSTRAINT fk_shift_till_transfers_shift    FOREIGN KEY (shift_id)    REFERENCES shifts(id)
);
