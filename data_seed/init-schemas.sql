-- ============================================================
-- SGU Tour — Consolidated 3-Schema MySQL 8.4 Initialization
-- Schemas: sgu_auth, sgu_catalog, sgu_order
-- Users:   sgu_auth_user, sgu_catalog_user, sgu_order_user (least-privilege)
-- Mount as /docker-entrypoint-initdb.d/00_init-schemas.sql:ro
-- ============================================================
SET NAMES utf8mb4;

CREATE DATABASE IF NOT EXISTS `sgu_auth`
  CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

CREATE DATABASE IF NOT EXISTS `sgu_catalog`
  CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

CREATE DATABASE IF NOT EXISTS `sgu_order`
  CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

-- Least-privilege users (both '%' for Docker network TCP and 'localhost' for socket).
-- Default dev passwords match .env.example; override via init hook if customized.
CREATE USER IF NOT EXISTS 'sgu_auth_user'@'%' IDENTIFIED BY 'change-me-auth';
CREATE USER IF NOT EXISTS 'sgu_auth_user'@'localhost' IDENTIFIED BY 'change-me-auth';
GRANT ALL PRIVILEGES ON `sgu_auth`.* TO 'sgu_auth_user'@'%';
GRANT ALL PRIVILEGES ON `sgu_auth`.* TO 'sgu_auth_user'@'localhost';

CREATE USER IF NOT EXISTS 'sgu_catalog_user'@'%' IDENTIFIED BY 'change-me-catalog';
CREATE USER IF NOT EXISTS 'sgu_catalog_user'@'localhost' IDENTIFIED BY 'change-me-catalog';
GRANT ALL PRIVILEGES ON `sgu_catalog`.* TO 'sgu_catalog_user'@'%';
GRANT ALL PRIVILEGES ON `sgu_catalog`.* TO 'sgu_catalog_user'@'localhost';

CREATE USER IF NOT EXISTS 'sgu_order_user'@'%' IDENTIFIED BY 'change-me-order';
CREATE USER IF NOT EXISTS 'sgu_order_user'@'localhost' IDENTIFIED BY 'change-me-order';
GRANT ALL PRIVILEGES ON `sgu_order`.* TO 'sgu_order_user'@'%';
GRANT ALL PRIVILEGES ON `sgu_order`.* TO 'sgu_order_user'@'localhost';

FLUSH PRIVILEGES;
