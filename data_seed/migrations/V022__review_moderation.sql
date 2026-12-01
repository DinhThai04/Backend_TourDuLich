-- Run against sgu_auth. Reviews already visible remain approved.
SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'reviews' AND COLUMN_NAME = 'moderation_status'
);
SET @sql := IF(@col_exists = 0,
  'ALTER TABLE reviews ADD COLUMN moderation_status VARCHAR(16) NOT NULL DEFAULT ''APPROVED''',
  'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
