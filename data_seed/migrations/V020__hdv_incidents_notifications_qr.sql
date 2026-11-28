-- V020: HDV Phase 3 — incidents, in-app user notifications, and QR attendance method

CREATE TABLE IF NOT EXISTS `departure_incident` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `departure_id` INT NOT NULL,
  `reported_by` INT NOT NULL,
  `severity` VARCHAR(16) NOT NULL,
  `category` VARCHAR(40) NOT NULL,
  `title` VARCHAR(200) NOT NULL,
  `description` VARCHAR(2000) NOT NULL,
  `status` VARCHAR(20) NOT NULL DEFAULT 'OPEN',
  `resolved_by` INT DEFAULT NULL,
  `resolved_at` DATETIME DEFAULT NULL,
  `resolution_note` VARCHAR(1000) DEFAULT NULL,
  `created_at` DATETIME NOT NULL,
  `updated_at` DATETIME NOT NULL,
  PRIMARY KEY (`id`),
  INDEX `ix_incident_departure` (`departure_id`, `status`),
  INDEX `ix_incident_severity` (`severity`, `status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `user_notification` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `user_id` INT NOT NULL,
  `type` VARCHAR(50) NOT NULL,
  `title` VARCHAR(200) NOT NULL,
  `body` VARCHAR(1000) NOT NULL,
  `entity_type` VARCHAR(40) DEFAULT NULL,
  `entity_id` INT DEFAULT NULL,
  `action_url` VARCHAR(300) DEFAULT NULL,
  `read_at` DATETIME DEFAULT NULL,
  `created_at` DATETIME NOT NULL,
  PRIMARY KEY (`id`),
  INDEX `ix_user_notif_user` (`user_id`, `read_at`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

ALTER TABLE `departure_attendance`
  ADD COLUMN IF NOT EXISTS `method` VARCHAR(16) NOT NULL DEFAULT 'MANUAL';
