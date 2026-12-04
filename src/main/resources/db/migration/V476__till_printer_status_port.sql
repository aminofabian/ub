-- Network receipt printers: keep the port the till prints to (never the host),
-- so the platform can check which ports shops use before the print bridge
-- limits network targets to 9100-9109 (ADR 0075, rollout step 1). ADR 0065.
-- NULL for USB / OS-queue printers, for no printer, and for reports from
-- builds that do not send it. Small table (one row per browser till).
ALTER TABLE till_printer_status
  ADD COLUMN printer_port INT NULL COMMENT 'network printers only; host is never stored';
