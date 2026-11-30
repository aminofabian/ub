-- One cashier hands their open till to another at the same counter. The outgoing cashier asks;
-- the incoming one signs in on that till, counts the drawer and confirms with their PIN. The
-- outgoing shift closes on that count and the incoming shift opens with it (ADR 0064).
CREATE TABLE shift_handovers (
  id               VARCHAR(36)   NOT NULL PRIMARY KEY,
  business_id      VARCHAR(36)   NOT NULL,
  branch_id        VARCHAR(36)   NOT NULL,
  shift_id         VARCHAR(36)   NOT NULL,
  till_device_key  VARCHAR(64)   NULL,
  from_user_id     VARCHAR(36)   NOT NULL,
  to_user_id       VARCHAR(36)   NOT NULL,
  status           VARCHAR(16)   NOT NULL,
  requested_at     TIMESTAMP(6)  NOT NULL,
  expires_at       TIMESTAMP(6)  NOT NULL,
  resolved_at      TIMESTAMP(6)  NULL,
  resolved_by      VARCHAR(36)   NULL,
  counted_cash     DECIMAL(14,2) NULL,
  new_shift_id     VARCHAR(36)   NULL,
  version          BIGINT        NOT NULL DEFAULT 0,
  KEY idx_shift_handovers_incoming (business_id, branch_id, to_user_id, status),
  KEY idx_shift_handovers_shift (shift_id, status),
  CONSTRAINT fk_shift_handovers_business FOREIGN KEY (business_id)  REFERENCES businesses(id),
  CONSTRAINT fk_shift_handovers_shift    FOREIGN KEY (shift_id)     REFERENCES shifts(id),
  CONSTRAINT fk_shift_handovers_from     FOREIGN KEY (from_user_id) REFERENCES users(id),
  CONSTRAINT fk_shift_handovers_to       FOREIGN KEY (to_user_id)   REFERENCES users(id)
);
