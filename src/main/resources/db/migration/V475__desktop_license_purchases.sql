-- Self-serve desktop licence purchase (ADR 0073). A till asks the online shop
-- for a payment link; the owner pays by M-Pesa to Kiosk; the online shop
-- issues the licence and the till installs it on its next check.

-- Prices a super-admin can change. duration_days NULL = all-time licence.
CREATE TABLE desktop_license_prices (
  plan_code      VARCHAR(16)    NOT NULL PRIMARY KEY,
  display_name   VARCHAR(64)    NOT NULL,
  duration_days  INT            NULL,
  price_kes      DECIMAL(12,2)  NOT NULL,
  active         BOOLEAN        NOT NULL DEFAULT TRUE,
  sort_order     INT            NOT NULL DEFAULT 0,
  updated_at     TIMESTAMP      NOT NULL DEFAULT CURRENT_TIMESTAMP
);

INSERT INTO desktop_license_prices (plan_code, display_name, duration_days, price_kes, active, sort_order) VALUES
  ('month',    '1 month',  30,   600.00,   TRUE, 1),
  ('year',     '1 year',   365,  6000.00,  TRUE, 2),
  ('lifetime', 'All time', NULL, 15000.00, TRUE, 3);

CREATE TABLE desktop_license_orders (
  id                   CHAR(36)       NOT NULL PRIMARY KEY,
  business_id          CHAR(36)       NOT NULL,
  machine_fingerprint  VARCHAR(128)   NOT NULL,
  plan_code            VARCHAR(16)    NOT NULL,
  plan_label           VARCHAR(64)    NOT NULL,
  duration_days        INT            NULL,
  amount_kes           DECIMAL(12,2)  NOT NULL,
  status               VARCHAR(16)    NOT NULL,
  pay_token_hash       CHAR(64)       NOT NULL,
  pay_token_expires_at TIMESTAMP      NOT NULL,
  phone_number         VARCHAR(32)    NULL,
  stk_push_id          CHAR(36)       NULL,
  payment_started_at   TIMESTAMP      NULL,
  pay_attempts         INT            NOT NULL DEFAULT 0,
  mpesa_receipt        VARCHAR(64)    NULL,
  paid_at              TIMESTAMP      NULL,
  license_issue_id     CHAR(36)       NULL,
  created_at           TIMESTAMP      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at           TIMESTAMP      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_dlo_business FOREIGN KEY (business_id) REFERENCES businesses (id),
  CONSTRAINT uq_dlo_pay_token UNIQUE (pay_token_hash),
  CONSTRAINT uq_dlo_mpesa_receipt UNIQUE (mpesa_receipt),
  INDEX idx_dlo_business_machine (business_id, machine_fingerprint, created_at)
);
