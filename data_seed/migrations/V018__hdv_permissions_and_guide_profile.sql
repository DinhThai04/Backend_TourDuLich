SET NAMES utf8mb4;

-- 1. Add must_change_password to users (idempotent)
SET @has_mcp := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'users' AND COLUMN_NAME = 'must_change_password'
);
SET @sql_mcp := IF(@has_mcp = 0,
    'ALTER TABLE `users` ADD COLUMN `must_change_password` TINYINT(1) NOT NULL DEFAULT 0',
    'SELECT 1');
PREPARE stmt_mcp FROM @sql_mcp;
EXECUTE stmt_mcp;
DEALLOCATE PREPARE stmt_mcp;

-- 2. Tour guide profile table (1-1 with users)
CREATE TABLE IF NOT EXISTS `tour_guide_profile` (
  `user_id` BIGINT NOT NULL,
  `guide_code` VARCHAR(32) NOT NULL,
  `full_name` VARCHAR(120) NOT NULL,
  `license_no` VARCHAR(64) DEFAULT NULL,
  `license_type` VARCHAR(16) DEFAULT NULL,
  `license_expiry` DATE DEFAULT NULL,
  `languages_json` JSON DEFAULT NULL,
  `specialties` VARCHAR(500) DEFAULT NULL,
  `public_phone` VARCHAR(30) DEFAULT NULL,
  `avatar_url` VARCHAR(500) DEFAULT NULL,
  `emergency_contact` VARCHAR(200) DEFAULT NULL,
  `availability_status` VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
  `notes` VARCHAR(1000) DEFAULT NULL,
  `updated_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`user_id`),
  UNIQUE KEY `uk_tour_guide_profile_code` (`guide_code`),
  KEY `ix_tour_guide_profile_status` (`availability_status`),
  CONSTRAINT `fk_tour_guide_profile_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 3. Tour guide unavailability windows
CREATE TABLE IF NOT EXISTS `guide_unavailability` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `user_id` BIGINT NOT NULL,
  `start_at` DATETIME(6) NOT NULL,
  `end_at` DATETIME(6) NOT NULL,
  `reason` VARCHAR(500) DEFAULT NULL,
  `status` VARCHAR(20) NOT NULL DEFAULT 'APPROVED',
  PRIMARY KEY (`id`),
  KEY `ix_guide_unavailability_user_dates` (`user_id`, `start_at`, `end_at`),
  CONSTRAINT `fk_guide_unavailability_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 4. Phase 1.1 Operator permissions (Vietnamese names)
INSERT INTO `permissions` (`code`, `name`, `api_path`, `method`, `module`)
SELECT 'GUIDES_READ', 'Xem danh sách và hồ sơ hướng dẫn viên', '/api/v1/auth/users/tour-guides', 'GET', 'OPERATIONS'
WHERE NOT EXISTS (SELECT 1 FROM `permissions` WHERE `code` = 'GUIDES_READ');

INSERT INTO `permissions` (`code`, `name`, `api_path`, `method`, `module`)
SELECT 'GUIDES_MANAGE', 'Quản lý hồ sơ và lịch bận hướng dẫn viên', '/api/v1/auth/users/tour-guides', 'POST', 'OPERATIONS'
WHERE NOT EXISTS (SELECT 1 FROM `permissions` WHERE `code` = 'GUIDES_MANAGE');

INSERT INTO `permissions` (`code`, `name`, `api_path`, `method`, `module`)
SELECT 'DEPARTURES_OPERATE', 'Điều hành lịch khởi hành và phân công hướng dẫn viên', '/api/v1/booking/operations/departures', 'PUT', 'OPERATIONS'
WHERE NOT EXISTS (SELECT 1 FROM `permissions` WHERE `code` = 'DEPARTURES_OPERATE');

INSERT INTO `permissions` (`code`, `name`, `api_path`, `method`, `module`)
SELECT 'TRIP_REPORTS_REVIEW', 'Duyệt báo cáo chuyến đi', '/api/v1/booking/operations/departures/{departureId}/manifest/report/review', 'POST', 'OPERATIONS'
WHERE NOT EXISTS (SELECT 1 FROM `permissions` WHERE `code` = 'TRIP_REPORTS_REVIEW');

-- 5. Seed role "Điều hành viên" with ONLY the 4 operator permissions (no finance/user/RBAC)
INSERT INTO `roles` (`name`, `active`, `description`)
SELECT 'Điều hành viên', 1, 'Điều phối lịch khởi hành, quản lý hướng dẫn viên và duyệt báo cáo chuyến đi.'
WHERE NOT EXISTS (SELECT 1 FROM `roles` WHERE `name` = 'Điều hành viên');

INSERT INTO `permission_role` (`role_id`, `permission_id`)
SELECT r.`id`, p.`id`
FROM `roles` r
JOIN `permissions` p ON p.`code` IN ('GUIDES_READ', 'GUIDES_MANAGE', 'DEPARTURES_OPERATE', 'TRIP_REPORTS_REVIEW')
WHERE r.`name` = 'Điều hành viên'
AND NOT EXISTS (
    SELECT 1 FROM `permission_role` pr WHERE pr.`role_id` = r.`id` AND pr.`permission_id` = p.`id`
);

-- 6. Grant the 4 new permissions to admin role as well
INSERT INTO `permission_role` (`role_id`, `permission_id`)
SELECT r.`id`, p.`id`
FROM `roles` r
JOIN `permissions` p ON p.`code` IN ('GUIDES_READ', 'GUIDES_MANAGE', 'DEPARTURES_OPERATE', 'TRIP_REPORTS_REVIEW')
WHERE LOWER(r.`name`) = 'admin'
AND NOT EXISTS (
    SELECT 1 FROM `permission_role` pr WHERE pr.`role_id` = r.`id` AND pr.`permission_id` = p.`id`
);
