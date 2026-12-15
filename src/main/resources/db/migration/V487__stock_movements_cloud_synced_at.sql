-- Desktop stock actions: mark a local stock movement once the online shop has
-- adopted it, so the till uploads it exactly once. Cloud-origin movements
-- mirrored onto the till are stamped too and are never sent back.
--
-- Adding the nullable marker is an expand-only change; the index backs the
-- per-till "unsynced local actions after the last stock baseline" query.
-- Idempotent for MySQL 8.4 / MariaDB 10.11.
SET @s := IF(
  (SELECT COUNT(*) FROM information_schema.COLUMNS
   WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'stock_movements'
     AND COLUMN_NAME = 'cloud_synced_at') = 0,
  'ALTER TABLE stock_movements ADD COLUMN cloud_synced_at TIMESTAMP(3) NULL',
  'SELECT 1');
PREPARE stmt FROM @s; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @s := IF(
  (SELECT COUNT(*) FROM information_schema.STATISTICS
   WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'stock_movements'
     AND INDEX_NAME = 'idx_sm_cloud_sync') = 0,
  'ALTER TABLE stock_movements ADD INDEX idx_sm_cloud_sync (business_id, cloud_synced_at, created_at)',
  'SELECT 1');
PREPARE stmt FROM @s; EXECUTE stmt; DEALLOCATE PREPARE stmt;
