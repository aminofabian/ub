-- Shared order-pad lines need a two-way desktop sync:
--   * deleted_at is a tombstone so a deletion on one side reaches the other
--     instead of the line being recreated by the next pull;
--   * cloud_synced_at marks a local line once the online shop has adopted it
--     (and stamps cloud-origin lines mirrored down so they are not pushed back).
--
-- Expand-only: both columns are nullable and existing rows need no backfill.
-- Idempotent for MySQL 8.4 / MariaDB 10.11.
SET @s := IF(
  (SELECT COUNT(*) FROM information_schema.COLUMNS
   WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order_pad_items'
     AND COLUMN_NAME = 'deleted_at') = 0,
  'ALTER TABLE order_pad_items ADD COLUMN deleted_at TIMESTAMP(6) NULL',
  'SELECT 1');
PREPARE stmt FROM @s; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @s := IF(
  (SELECT COUNT(*) FROM information_schema.COLUMNS
   WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order_pad_items'
     AND COLUMN_NAME = 'cloud_synced_at') = 0,
  'ALTER TABLE order_pad_items ADD COLUMN cloud_synced_at TIMESTAMP(3) NULL',
  'SELECT 1');
PREPARE stmt FROM @s; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @s := IF(
  (SELECT COUNT(*) FROM information_schema.STATISTICS
   WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order_pad_items'
     AND INDEX_NAME = 'idx_opi_desktop_sync') = 0,
  'ALTER TABLE order_pad_items ADD INDEX idx_opi_desktop_sync (business_id, updated_at, id)',
  'SELECT 1');
PREPARE stmt FROM @s; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @s := IF(
  (SELECT COUNT(*) FROM information_schema.STATISTICS
   WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order_pad_items'
     AND INDEX_NAME = 'idx_opi_cloud_sync') = 0,
  'ALTER TABLE order_pad_items ADD INDEX idx_opi_cloud_sync (business_id, cloud_synced_at)',
  'SELECT 1');
PREPARE stmt FROM @s; EXECUTE stmt; DEALLOCATE PREPARE stmt;
