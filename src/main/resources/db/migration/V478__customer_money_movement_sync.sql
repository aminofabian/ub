-- Customer tabs, wallets and loyalty points sync between a Kiosk Desktop till
-- and the cloud as movements, not balances (ADR 0078 §2, §3).
--
-- Each movement table gets:
--   customer_id  the customer the row belongs to. Shared by both sides, unlike
--                credit_account_id, which each side generates on its own.
--   origin       'local' = written on this side (it travels to the other);
--                'remote' = received from the other side (never sent back);
--                'cutover' = this side's one-off cut-over adjustment (never travels).
--   delta        the signed change the row made to its stored total (balance_owed,
--                wallet_balance or loyalty_points). A credit 'adjustment' is +amount
--                on some paths and -amount on others, so the type and amount alone
--                cannot tell the receiving side which way to move the total.
--   synced_at    till only: when the cloud confirmed it has the row.
--
-- No backfill. Rows written before this release keep NULLs and never travel;
-- only movements after a shop's cut-over do (§3).
--
-- All columns are nullable and added at the end, so MySQL 8 adds them in place
-- without copying the table.

ALTER TABLE credit_transactions
  ADD COLUMN customer_id CHAR(36) NULL,
  ADD COLUMN origin VARCHAR(8) NULL,
  ADD COLUMN delta DECIMAL(14, 2) NULL,
  ADD COLUMN synced_at TIMESTAMP(3) NULL;

CREATE INDEX idx_credit_txn_movement_sync
  ON credit_transactions (business_id, origin, created_at, id);

ALTER TABLE wallet_transactions
  ADD COLUMN customer_id CHAR(36) NULL,
  ADD COLUMN origin VARCHAR(8) NULL,
  ADD COLUMN delta DECIMAL(14, 2) NULL,
  ADD COLUMN synced_at TIMESTAMP(3) NULL;

CREATE INDEX idx_wt_movement_sync
  ON wallet_transactions (business_id, origin, created_at, id);

ALTER TABLE loyalty_transactions
  ADD COLUMN customer_id CHAR(36) NULL,
  ADD COLUMN origin VARCHAR(8) NULL,
  ADD COLUMN delta INT NULL,
  ADD COLUMN synced_at TIMESTAMP(3) NULL;

CREATE INDEX idx_lt_movement_sync
  ON loyalty_transactions (business_id, origin, created_at, id);

-- D2: the same store credit or points spent on both sides while offline is
-- applied on both, so a wallet or points total may go negative. The domain
-- services still refuse to spend below zero locally.
-- `DROP CONSTRAINT` is portable (MySQL 8.0.19+ and MariaDB 10.2+), as in V56/V347.
ALTER TABLE credit_accounts
  DROP CONSTRAINT chk_credit_wallet_balance_nonneg;

ALTER TABLE credit_accounts
  DROP CONSTRAINT chk_loyalty_points_nonneg;

-- D4: credit limit and suspension are last-writer-wins by this time.
-- NULL means never changed since this release (it loses to any dated change).
ALTER TABLE credit_accounts
  ADD COLUMN credit_settings_changed_at TIMESTAMP(3) NULL;

-- One row per business, on each side, for the movement sync's state.
-- Cloud: status requested -> compared -> resolved -> active; till_id is the PC
-- (its local business id) the cut-over was done with.
-- Till: status compared -> active; pull_cursor_* is the cloud -> till cursor.
-- *_floor_at: movements created at or after it travel; earlier ones are in the
-- totals that were compared at cut-over.
CREATE TABLE customer_movement_sync (
  business_id       CHAR(36)     NOT NULL,
  status            VARCHAR(16)  NOT NULL,
  till_id           VARCHAR(64)  NULL,
  till_floor_at     TIMESTAMP(3) NULL,
  cloud_floor_at    TIMESTAMP(3) NULL,
  requested_at      TIMESTAMP(3) NULL,
  requested_by      CHAR(36)     NULL,
  compared_at       TIMESTAMP(3) NULL,
  resolved_at       TIMESTAMP(3) NULL,
  resolved_by       CHAR(36)     NULL,
  activated_at      TIMESTAMP(3) NULL,
  pull_cursor_at    TIMESTAMP(3) NULL,
  pull_cursor_id    CHAR(36)     NULL,
  created_at        TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at        TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  version           BIGINT       NOT NULL DEFAULT 0,
  PRIMARY KEY (business_id),
  CONSTRAINT fk_cms_business FOREIGN KEY (business_id) REFERENCES businesses (id)
);

-- Cloud only: one row per customer whose totals differed at cut-over, with the
-- owner's choice of side. The till applies its own adjustment rows by id.
CREATE TABLE customer_movement_cutover_lines (
  id                 CHAR(36)       NOT NULL,
  business_id        CHAR(36)       NOT NULL,
  customer_id        CHAR(36)       NOT NULL,
  customer_name      VARCHAR(255)   NULL,
  till_owed          DECIMAL(14, 2) NULL,
  till_wallet        DECIMAL(14, 2) NULL,
  till_points        INT            NULL,
  till_changed_at    TIMESTAMP(3)   NULL,
  cloud_owed         DECIMAL(14, 2) NULL,
  cloud_wallet       DECIMAL(14, 2) NULL,
  cloud_points       INT            NULL,
  cloud_changed_at   TIMESTAMP(3)   NULL,
  suggested_side     VARCHAR(8)     NOT NULL,
  chosen_side        VARCHAR(8)     NULL,
  till_applied_at    TIMESTAMP(3)   NULL,
  created_at         TIMESTAMP(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uq_cmcl_business_customer (business_id, customer_id),
  CONSTRAINT fk_cmcl_business FOREIGN KEY (business_id) REFERENCES businesses (id)
);
