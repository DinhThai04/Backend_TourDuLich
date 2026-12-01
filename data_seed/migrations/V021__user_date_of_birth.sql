-- V021: Add optional date_of_birth column to sgu_auth.users (idempotent)
SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'users' AND COLUMN_NAME = 'date_of_birth'
);
SET @sql := IF(@col_exists = 0, 'ALTER TABLE users ADD COLUMN date_of_birth DATE NULL AFTER address', 'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
