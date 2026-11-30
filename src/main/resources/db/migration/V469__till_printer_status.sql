-- Receipt printer status per till, so the platform can see which tenants have a
-- printer working (Super Admin → Businesses → Printer). ADR 0065.
--
-- One row per browser till (business_id + the browser's X-Till-Device-Id), kept
-- up to date by the Cashier after it prints or picks a printer. It holds the
-- latest state only, not a history. Network printers keep no host/IP here.

CREATE TABLE till_printer_status (
  id                CHAR(36)     NOT NULL,
  business_id       CHAR(36)     NOT NULL,
  device_key        VARCHAR(64)  NOT NULL,
  branch_id         CHAR(36)     NULL,
  last_user_id      CHAR(36)     NULL,
  connection_type   VARCHAR(16)  NOT NULL COMMENT 'system, network or none',
  printer_name      VARCHAR(191) NULL,
  bridge_version    VARCHAR(32)  NULL,
  bridge_platform   VARCHAR(32)  NULL,
  last_outcome      VARCHAR(16)  NOT NULL COMMENT 'printed, failed, no_printer, bridge_down, configured',
  last_failure      VARCHAR(191) NULL,
  reported_at       DATETIME(3)  NOT NULL COMMENT 'till clock, clamped to server time; newest report wins',
  last_printed_at   DATETIME(3)  NULL,
  last_failed_at    DATETIME(3)  NULL,
  created_at        DATETIME(3)  NOT NULL,
  updated_at        DATETIME(3)  NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uq_tps_device (business_id, device_key),
  KEY idx_tps_reported (reported_at),
  CONSTRAINT fk_tps_business FOREIGN KEY (business_id) REFERENCES businesses (id)
);

-- Kiosk Desktop reports its printer mode on its daily check-in. Self-reported
-- by an unauthenticated check-in, so display only.
ALTER TABLE desktop_installs
  ADD COLUMN printer_mode       VARCHAR(16) NULL COMMENT 'system, network or none',
  ADD COLUMN printer_configured TINYINT(1)  NULL;
