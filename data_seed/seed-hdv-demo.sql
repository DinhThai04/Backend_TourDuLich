-- ============================================================
-- HDV Module Demo Seed Script (Phase 7.1 — Idempotent)
-- Target: Consolidated MySQL 8.4 instance (sgu_auth, sgu_catalog, sgu_order)
-- Password for all seeded HDV / Dispatcher accounts: user12345
-- Run: mysql -u root -p < data_seed/seed-hdv-demo.sql
-- ============================================================

SET NAMES utf8mb4;

-- ============================================================
-- 1. sgu_auth: 3 Tour Guides + 1 Dispatcher ("Điều hành viên")
-- ============================================================
USE `sgu_auth`;

SET @demo_pw = '$2a$10$AaQ5Lv1G8p40bxPT6gxV6.96boUpi2iPkXG75O/T7TCp4k7k660L6'; -- bcrypt("user12345")
SET @role_guide = (SELECT `id` FROM `roles` WHERE `name` = 'Hướng dẫn viên' LIMIT 1);
SET @role_ops   = (SELECT `id` FROM `roles` WHERE `name` = 'Điều hành viên' LIMIT 1);

-- 1a. Dispatcher account
INSERT INTO `users` (`username`, `email`, `password`, `phone`, `address`, `role_id`, `status`, `provider`, `must_change_password`)
SELECT 'dieu_hanh', 'dieu.hanh@sgu-tour.example', @demo_pw, '0908000010', 'TP. Hồ Chí Minh', @role_ops, 'ACTIVE', 'LOCAL', 0
WHERE NOT EXISTS (SELECT 1 FROM `users` WHERE `email` = 'dieu.hanh@sgu-tour.example');

-- 1b. Guide 1: Active, International license valid +365 days
INSERT INTO `users` (`username`, `email`, `password`, `phone`, `address`, `role_id`, `status`, `provider`, `must_change_password`)
SELECT 'hdv_an', 'hdv.an@sgu-tour.example', @demo_pw, '0908000101', 'TP. Hồ Chí Minh', @role_guide, 'ACTIVE', 'LOCAL', 0
WHERE NOT EXISTS (SELECT 1 FROM `users` WHERE `email` = 'hdv.an@sgu-tour.example');
SET @hdv_an_id = (SELECT `id` FROM `users` WHERE `email` = 'hdv.an@sgu-tour.example' LIMIT 1);

INSERT INTO `tour_guide_profile`
  (`user_id`, `guide_code`, `full_name`, `license_no`, `license_type`, `license_expiry`, `languages_json`, `specialties`, `public_phone`, `avatar_url`, `emergency_contact`, `availability_status`, `notes`, `updated_at`)
VALUES
  (@hdv_an_id, 'HDV-0001', 'Nguyễn Minh An', '179240001', 'QUOC_TE', DATE_ADD(CURDATE(), INTERVAL 365 DAY), '["vi","en"]', 'Miền Trung, Di sản UNESCO, Phú Quốc', '0908000101', NULL, '0908999101 (Gia đình)', 'ACTIVE', 'Hướng dẫn viên tuyến quốc tế & đoàn doanh nghiệp.', NOW(6))
ON DUPLICATE KEY UPDATE
  `full_name` = VALUES(`full_name`),
  `license_expiry` = VALUES(`license_expiry`),
  `availability_status` = 'ACTIVE',
  `updated_at` = NOW(6);

-- 1c. Guide 2: Active, Domestic license expiring in 20 days (triggers GUIDE_LICENSE_EXPIRING)
INSERT INTO `users` (`username`, `email`, `password`, `phone`, `address`, `role_id`, `status`, `provider`, `must_change_password`)
SELECT 'hdv_binh', 'hdv.binh@sgu-tour.example', @demo_pw, '0908000102', 'Đà Nẵng', @role_guide, 'ACTIVE', 'LOCAL', 0
WHERE NOT EXISTS (SELECT 1 FROM `users` WHERE `email` = 'hdv.binh@sgu-tour.example');
SET @hdv_binh_id = (SELECT `id` FROM `users` WHERE `email` = 'hdv.binh@sgu-tour.example' LIMIT 1);

INSERT INTO `tour_guide_profile`
  (`user_id`, `guide_code`, `full_name`, `license_no`, `license_type`, `license_expiry`, `languages_json`, `specialties`, `public_phone`, `avatar_url`, `emergency_contact`, `availability_status`, `notes`, `updated_at`)
VALUES
  (@hdv_binh_id, 'HDV-0002', 'Trần Quốc Bình', '148220045', 'NOI_DIA', DATE_ADD(CURDATE(), INTERVAL 20 DAY), '["vi","en","zh"]', 'Đà Lạt, Nha Trang, Tây Nguyên', '0908000102', NULL, '0908999102 (Người thân)', 'ACTIVE', 'Thẻ nội địa sắp hết hạn trong 20 ngày, cần gia hạn.', NOW(6))
ON DUPLICATE KEY UPDATE
  `full_name` = VALUES(`full_name`),
  `license_expiry` = VALUES(`license_expiry`),
  `availability_status` = 'ACTIVE',
  `updated_at` = NOW(6);

-- 1d. Guide 3: ON_LEAVE + active unavailability window
INSERT INTO `users` (`username`, `email`, `password`, `phone`, `address`, `role_id`, `status`, `provider`, `must_change_password`)
SELECT 'hdv_chi', 'hdv.chi@sgu-tour.example', @demo_pw, '0908000103', 'Hà Nội', @role_guide, 'ACTIVE', 'LOCAL', 0
WHERE NOT EXISTS (SELECT 1 FROM `users` WHERE `email` = 'hdv.chi@sgu-tour.example');
SET @hdv_chi_id = (SELECT `id` FROM `users` WHERE `email` = 'hdv.chi@sgu-tour.example' LIMIT 1);

INSERT INTO `tour_guide_profile`
  (`user_id`, `guide_code`, `full_name`, `license_no`, `license_type`, `license_expiry`, `languages_json`, `specialties`, `public_phone`, `avatar_url`, `emergency_contact`, `availability_status`, `notes`, `updated_at`)
VALUES
  (@hdv_chi_id, 'HDV-0003', 'Lê Thị Kim Chi', '101230088', 'NOI_DIA', DATE_ADD(CURDATE(), INTERVAL 180 DAY), '["vi","ja"]', 'Hà Nội, Hạ Long, Sa Pa', '0908000103', NULL, '0908999103 (Gia đình)', 'ON_LEAVE', 'Đang nghỉ phép năm theo kế hoạch.', NOW(6))
ON DUPLICATE KEY UPDATE
  `full_name` = VALUES(`full_name`),
  `license_expiry` = VALUES(`license_expiry`),
  `availability_status` = 'ON_LEAVE',
  `updated_at` = NOW(6);

INSERT INTO `guide_unavailability` (`user_id`, `start_at`, `end_at`, `reason`, `status`)
SELECT @hdv_chi_id, DATE_SUB(NOW(6), INTERVAL 1 DAY), DATE_ADD(NOW(6), INTERVAL 7 DAY), 'Nghỉ phép năm (demo)', 'APPROVED'
WHERE NOT EXISTS (
  SELECT 1 FROM `guide_unavailability`
  WHERE `user_id` = @hdv_chi_id AND `reason` = 'Nghỉ phép năm (demo)'
);

SET @customer_u1 = (SELECT `id` FROM `users` WHERE `username` = 'user1' LIMIT 1);
SET @customer_u2 = (SELECT `id` FROM `users` WHERE `username` = 'user2' LIMIT 1);
SET @admin_id    = (SELECT `id` FROM `users` WHERE `username` = 'admin' LIMIT 1);

-- ============================================================
-- 2. sgu_catalog: 6 Relative-Time Demo Departures + Meeting Points
-- ============================================================
USE `sgu_catalog`;

SET @tour_1 = (SELECT `id` FROM `tour` ORDER BY `id` ASC LIMIT 1);
SET @tour_2 = COALESCE((SELECT `id` FROM `tour` ORDER BY `id` ASC LIMIT 1 OFFSET 1), @tour_1);
SET @veh_29 = COALESCE((SELECT `id` FROM `vehicles` WHERE `id` = 'VH-OTO-29' LIMIT 1), (SELECT `id` FROM `vehicles` LIMIT 1));

-- 2a. SCHEDULED unassigned (+3 days)
INSERT INTO `tour_departure` (`available_seats`, `departure_date`, `return_date`, `tour_code`, `tour_id`, `capacity`, `version`, `operational_status`, `operating_vehicle_id`)
SELECT 25, DATE_ADD(NOW(6), INTERVAL 3 DAY), DATE_ADD(NOW(6), INTERVAL 5 DAY), 'SGU-HDV-DEMO-SCHED', @tour_1, 29, 0, 'OPEN', @veh_29
WHERE NOT EXISTS (SELECT 1 FROM `tour_departure` WHERE `tour_code` = 'SGU-HDV-DEMO-SCHED');
SET @dep_sched = (SELECT `id` FROM `tour_departure` WHERE `tour_code` = 'SGU-HDV-DEMO-SCHED' LIMIT 1);

INSERT INTO `departure_meeting_point` (`departure_id`, `address`, `landmark`, `arrival_time`, `directions_url`, `updated_by`, `updated_at`, `revision_key`)
VALUES (@dep_sched, '273 An Dương Vương, Quận 5, TP.HCM', 'Cổng chính ĐH Sài Gòn', '06:30', 'https://maps.google.com/?q=10.7599,106.6822', @admin_id, NOW(6), '11111111-1111-1111-1111-111111111101')
ON DUPLICATE KEY UPDATE `address` = VALUES(`address`), `updated_at` = NOW(6);

-- 2b. BOARDING today (+45 minutes) with 2 pickup points
INSERT INTO `tour_departure` (`available_seats`, `departure_date`, `return_date`, `tour_code`, `tour_id`, `capacity`, `version`, `operational_status`, `operating_vehicle_id`)
SELECT 25, DATE_ADD(NOW(6), INTERVAL 45 MINUTE), DATE_ADD(NOW(6), INTERVAL 2 DAY), 'SGU-HDV-DEMO-BOARD', @tour_1, 29, 0, 'OPEN', @veh_29
WHERE NOT EXISTS (SELECT 1 FROM `tour_departure` WHERE `tour_code` = 'SGU-HDV-DEMO-BOARD');
SET @dep_board = (SELECT `id` FROM `tour_departure` WHERE `tour_code` = 'SGU-HDV-DEMO-BOARD' LIMIT 1);

INSERT INTO `departure_meeting_point` (`departure_id`, `address`, `landmark`, `arrival_time`, `directions_url`, `updated_by`, `updated_at`, `revision_key`)
VALUES (@dep_board, '273 An Dương Vương, Quận 5, TP.HCM', 'Cổng chính ĐH Sài Gòn', '06:00', 'https://maps.google.com/?q=10.7599,106.6822', @admin_id, NOW(6), '11111111-1111-1111-1111-111111111102')
ON DUPLICATE KEY UPDATE `address` = VALUES(`address`), `updated_at` = NOW(6);

INSERT INTO `departure_extra_meeting_point` (`departure_id`, `stop_order`, `address`, `landmark`, `arrival_time`, `directions_url`, `revision_key`)
VALUES (@dep_board, 1, 'Ngã tư Hàng Xanh, Bình Thạnh, TP.HCM', 'Trạm xăng Comeco Hàng Xanh', '06:25:00', 'https://maps.google.com/?q=10.8012,106.7114', '11111111-1111-1111-1111-111111111122')
ON DUPLICATE KEY UPDATE `address` = VALUES(`address`);

-- 2c. IN_PROGRESS (started 2 hours ago, returns in +2 days)
INSERT INTO `tour_departure` (`available_seats`, `departure_date`, `return_date`, `tour_code`, `tour_id`, `capacity`, `version`, `operational_status`, `operating_vehicle_id`)
SELECT 27, DATE_SUB(NOW(6), INTERVAL 2 HOUR), DATE_ADD(NOW(6), INTERVAL 2 DAY), 'SGU-HDV-DEMO-INPROG', @tour_2, 29, 0, 'OPEN', @veh_29
WHERE NOT EXISTS (SELECT 1 FROM `tour_departure` WHERE `tour_code` = 'SGU-HDV-DEMO-INPROG');
SET @dep_inprog = (SELECT `id` FROM `tour_departure` WHERE `tour_code` = 'SGU-HDV-DEMO-INPROG' LIMIT 1);

INSERT INTO `departure_meeting_point` (`departure_id`, `address`, `landmark`, `arrival_time`, `directions_url`, `updated_by`, `updated_at`, `revision_key`)
VALUES (@dep_inprog, 'Nhà Văn hóa Thanh Niên, Quận 1, TP.HCM', 'Cổng số 4 Phạm Ngọc Thạch', '05:30', 'https://maps.google.com/?q=10.7826,106.6975', @admin_id, NOW(6), '11111111-1111-1111-1111-111111111103')
ON DUPLICATE KEY UPDATE `address` = VALUES(`address`), `updated_at` = NOW(6);

-- 2d. AWAITING_CLOSEOUT (departed -3 days, returned -8 hours, SUBMITTED report)
INSERT INTO `tour_departure` (`available_seats`, `departure_date`, `return_date`, `tour_code`, `tour_id`, `capacity`, `version`, `operational_status`, `operating_vehicle_id`)
SELECT 27, DATE_SUB(NOW(6), INTERVAL 3 DAY), DATE_SUB(NOW(6), INTERVAL 8 HOUR), 'SGU-HDV-DEMO-AWAIT', @tour_2, 29, 0, 'OPEN', @veh_29
WHERE NOT EXISTS (SELECT 1 FROM `tour_departure` WHERE `tour_code` = 'SGU-HDV-DEMO-AWAIT');
SET @dep_await = (SELECT `id` FROM `tour_departure` WHERE `tour_code` = 'SGU-HDV-DEMO-AWAIT' LIMIT 1);

INSERT INTO `departure_meeting_point` (`departure_id`, `address`, `landmark`, `arrival_time`, `directions_url`, `updated_by`, `updated_at`, `revision_key`)
VALUES (@dep_await, 'Sân bay Tân Sơn Nhất, Tân Bình, TP.HCM', 'Ga Quốc nội - Cổng D2', '07:00', 'https://maps.google.com/?q=10.8185,106.6588', @admin_id, NOW(6), '11111111-1111-1111-1111-111111111104')
ON DUPLICATE KEY UPDATE `address` = VALUES(`address`), `updated_at` = NOW(6);

-- 2e. COMPLETED (departed -10 days, returned -8 days, APPROVED report + mixed attendance)
INSERT INTO `tour_departure` (`available_seats`, `departure_date`, `return_date`, `tour_code`, `tour_id`, `capacity`, `version`, `operational_status`, `operating_vehicle_id`)
SELECT 26, DATE_SUB(NOW(6), INTERVAL 10 DAY), DATE_SUB(NOW(6), INTERVAL 8 DAY), 'SGU-HDV-DEMO-COMP', @tour_1, 29, 0, 'OPEN', @veh_29
WHERE NOT EXISTS (SELECT 1 FROM `tour_departure` WHERE `tour_code` = 'SGU-HDV-DEMO-COMP');
SET @dep_comp = (SELECT `id` FROM `tour_departure` WHERE `tour_code` = 'SGU-HDV-DEMO-COMP' LIMIT 1);

INSERT INTO `departure_meeting_point` (`departure_id`, `address`, `landmark`, `arrival_time`, `directions_url`, `updated_by`, `updated_at`, `revision_key`)
VALUES (@dep_comp, '273 An Dương Vương, Quận 5, TP.HCM', 'Cổng chính ĐH Sài Gòn', '06:00', 'https://maps.google.com/?q=10.7599,106.6822', @admin_id, NOW(6), '11111111-1111-1111-1111-111111111105')
ON DUPLICATE KEY UPDATE `address` = VALUES(`address`), `updated_at` = NOW(6);

-- 2f. DECLINED departure (+2 days, guide declined assignment)
INSERT INTO `tour_departure` (`available_seats`, `departure_date`, `return_date`, `tour_code`, `tour_id`, `capacity`, `version`, `operational_status`, `operating_vehicle_id`)
SELECT 29, DATE_ADD(NOW(6), INTERVAL 2 DAY), DATE_ADD(NOW(6), INTERVAL 4 DAY), 'SGU-HDV-DEMO-DECL', @tour_2, 29, 0, 'OPEN', @veh_29
WHERE NOT EXISTS (SELECT 1 FROM `tour_departure` WHERE `tour_code` = 'SGU-HDV-DEMO-DECL');
SET @dep_decl = (SELECT `id` FROM `tour_departure` WHERE `tour_code` = 'SGU-HDV-DEMO-DECL' LIMIT 1);

INSERT INTO `departure_meeting_point` (`departure_id`, `address`, `landmark`, `arrival_time`, `directions_url`, `updated_by`, `updated_at`, `revision_key`)
VALUES (@dep_decl, 'Công viên 23/9, Quận 1, TP.HCM', 'Khu B - Đối diện Phạm Ngũ Lão', '06:15', 'https://maps.google.com/?q=10.7684,106.6917', @admin_id, NOW(6), '11111111-1111-1111-1111-111111111106')
ON DUPLICATE KEY UPDATE `address` = VALUES(`address`), `updated_at` = NOW(6);

-- ============================================================
-- 3. sgu_order: Manifests, Assignments, Bookings, Attendance, Reports
-- ============================================================
USE `sgu_order`;

-- 3a. Manifests
INSERT INTO `departure_manifest` (`departure_id`, `actual_departure_at`, `confirmed_by`, `completed_at`, `completed_by`, `closeout_note`, `outcome`)
VALUES
  (@dep_sched,  NULL, NULL, NULL, NULL, NULL, NULL),
  (@dep_board,  NULL, NULL, NULL, NULL, NULL, NULL),
  (@dep_inprog, DATE_SUB(NOW(6), INTERVAL 2 HOUR), @hdv_an_id, NULL, NULL, NULL, NULL),
  (@dep_await,  DATE_SUB(NOW(6), INTERVAL 3 DAY),  @hdv_binh_id, NULL, NULL, NULL, NULL),
  (@dep_comp,   DATE_SUB(NOW(6), INTERVAL 10 DAY), @hdv_an_id, DATE_SUB(NOW(), INTERVAL 8 DAY), @admin_id, 'Đoàn về an toàn, đối soát đầy đủ.', 'COMPLETED'),
  (@dep_decl,   NULL, NULL, NULL, NULL, NULL, NULL)
ON DUPLICATE KEY UPDATE
  `actual_departure_at` = VALUES(`actual_departure_at`),
  `completed_at` = VALUES(`completed_at`),
  `outcome` = VALUES(`outcome`);

-- 3b. Guide assignments (SCHED intentionally unassigned!)
INSERT INTO `departure_guide_assignment` (`departure_id`, `guide_account_id`, `assigned_by`, `assigned_at`, `status`, `responded_at`, `decline_reason`)
VALUES
  (@dep_board,  @hdv_an_id,   @admin_id, DATE_SUB(NOW(), INTERVAL 2 DAY),  'ACKNOWLEDGED', DATE_SUB(NOW(), INTERVAL 36 HOUR), NULL),
  (@dep_inprog, @hdv_an_id,   @admin_id, DATE_SUB(NOW(), INTERVAL 4 DAY),  'ACKNOWLEDGED', DATE_SUB(NOW(), INTERVAL 3 DAY),   NULL),
  (@dep_await,  @hdv_binh_id, @admin_id, DATE_SUB(NOW(), INTERVAL 6 DAY),  'ACKNOWLEDGED', DATE_SUB(NOW(), INTERVAL 5 DAY),   NULL),
  (@dep_comp,   @hdv_an_id,   @admin_id, DATE_SUB(NOW(), INTERVAL 14 DAY), 'ACKNOWLEDGED', DATE_SUB(NOW(), INTERVAL 13 DAY),  NULL),
  (@dep_decl,   @hdv_binh_id, @admin_id, DATE_SUB(NOW(), INTERVAL 6 HOUR), 'DECLINED',     DATE_SUB(NOW(), INTERVAL 1 HOUR),  'Trùng lịch công việc gia đình đột xuất')
ON DUPLICATE KEY UPDATE
  `guide_account_id` = VALUES(`guide_account_id`),
  `status` = VALUES(`status`),
  `responded_at` = VALUES(`responded_at`),
  `decline_reason` = VALUES(`decline_reason`);

-- 3c. BOARDING departure: 2 confirmed bookings across 2 pickup points
INSERT INTO `booking` (`account_id`, `created_at`, `status`, `tour_departure_id`, `client_key`)
SELECT @customer_u1, DATE_SUB(NOW(6), INTERVAL 5 DAY), 'CONFIRMED', @dep_board, 'hdv-demo-board-bk-1'
WHERE NOT EXISTS (SELECT 1 FROM `booking` WHERE `client_key` = 'hdv-demo-board-bk-1');
SET @bk_board_1 = (SELECT `id` FROM `booking` WHERE `client_key` = 'hdv-demo-board-bk-1' LIMIT 1);

INSERT INTO `booking_reservation` (`booking_id`, `departure_id`, `departure_at`, `seats`, `status`, `expires_at`, `created_at`, `updated_at`)
VALUES (@bk_board_1, @dep_board, DATE_ADD(NOW(6), INTERVAL 45 MINUTE), 2, 'PAID', DATE_ADD(NOW(6), INTERVAL 1 DAY), DATE_SUB(NOW(6), INTERVAL 5 DAY), NOW(6))
ON DUPLICATE KEY UPDATE `status` = 'PAID', `updated_at` = NOW(6);

INSERT INTO `booking_pickup_snapshot` (`booking_id`, `departure_id`, `address`, `landmark`, `arrival_time`, `directions_url`, `confirmed_at`, `meeting_point_id`)
VALUES (@bk_board_1, @dep_board, '273 An Dương Vương, Quận 5, TP.HCM', 'Cổng chính ĐH Sài Gòn', '06:00:00', 'https://maps.google.com/?q=10.7599,106.6822', DATE_SUB(NOW(), INTERVAL 4 DAY), '11111111-1111-1111-1111-111111111102')
ON DUPLICATE KEY UPDATE `address` = VALUES(`address`);

INSERT INTO `customer` (`address`, `booking_type`, `birthdate`, `full_name`, `gender`, `status`, `booking_id`)
SELECT 'Quận 5, TP.HCM', 'ADULT', '1992-05-14', 'Phạm Hoàng Nam', 1, 'BOOKED', @bk_board_1
WHERE NOT EXISTS (SELECT 1 FROM `customer` WHERE `booking_id` = @bk_board_1 AND `full_name` = 'Phạm Hoàng Nam');
INSERT INTO `customer` (`address`, `booking_type`, `birthdate`, `full_name`, `gender`, `status`, `booking_id`, `guardian_name`, `guardian_phone`)
SELECT 'Quận 5, TP.HCM', 'CHILD', '2016-09-20', 'Phạm Bảo Anh', 0, 'BOOKED', @bk_board_1, 'Phạm Hoàng Nam', '0901000001'
WHERE NOT EXISTS (SELECT 1 FROM `customer` WHERE `booking_id` = @bk_board_1 AND `full_name` = 'Phạm Bảo Anh');

INSERT INTO `booking` (`account_id`, `created_at`, `status`, `tour_departure_id`, `client_key`)
SELECT @customer_u2, DATE_SUB(NOW(6), INTERVAL 4 DAY), 'CONFIRMED', @dep_board, 'hdv-demo-board-bk-2'
WHERE NOT EXISTS (SELECT 1 FROM `booking` WHERE `client_key` = 'hdv-demo-board-bk-2');
SET @bk_board_2 = (SELECT `id` FROM `booking` WHERE `client_key` = 'hdv-demo-board-bk-2' LIMIT 1);

INSERT INTO `booking_reservation` (`booking_id`, `departure_id`, `departure_at`, `seats`, `status`, `expires_at`, `created_at`, `updated_at`)
VALUES (@bk_board_2, @dep_board, DATE_ADD(NOW(6), INTERVAL 45 MINUTE), 2, 'PAID', DATE_ADD(NOW(6), INTERVAL 1 DAY), DATE_SUB(NOW(6), INTERVAL 4 DAY), NOW(6))
ON DUPLICATE KEY UPDATE `status` = 'PAID', `updated_at` = NOW(6);

INSERT INTO `booking_pickup_snapshot` (`booking_id`, `departure_id`, `address`, `landmark`, `arrival_time`, `directions_url`, `confirmed_at`, `meeting_point_id`)
VALUES (@bk_board_2, @dep_board, 'Ngã tư Hàng Xanh, Bình Thạnh, TP.HCM', 'Trạm xăng Comeco Hàng Xanh', '06:25:00', 'https://maps.google.com/?q=10.8012,106.7114', DATE_SUB(NOW(), INTERVAL 3 DAY), '11111111-1111-1111-1111-111111111122')
ON DUPLICATE KEY UPDATE `address` = VALUES(`address`);

INSERT INTO `customer` (`address`, `booking_type`, `birthdate`, `full_name`, `gender`, `status`, `booking_id`)
SELECT 'Bình Thạnh, TP.HCM', 'ADULT', '1995-03-11', 'Võ Thị Thu Hà', 0, 'BOOKED', @bk_board_2
WHERE NOT EXISTS (SELECT 1 FROM `customer` WHERE `booking_id` = @bk_board_2 AND `full_name` = 'Võ Thị Thu Hà');
INSERT INTO `customer` (`address`, `booking_type`, `birthdate`, `full_name`, `gender`, `status`, `booking_id`)
SELECT 'Bình Thạnh, TP.HCM', 'ADULT', '1994-11-02', 'Đỗ Minh Khoa', 1, 'BOOKED', @bk_board_2
WHERE NOT EXISTS (SELECT 1 FROM `customer` WHERE `booking_id` = @bk_board_2 AND `full_name` = 'Đỗ Minh Khoa');

SET @c_board_1 = (SELECT `id` FROM `customer` WHERE `booking_id` = @bk_board_1 AND `full_name` = 'Phạm Hoàng Nam' LIMIT 1);
INSERT INTO `departure_attendance` (`departure_id`, `customer_id`, `status`, `updated_at`, `updated_by`, `note`)
VALUES (@dep_board, @c_board_1, 'BOARDED', NOW(), @hdv_an_id, 'Đã check-in tại điểm đón chính')
ON DUPLICATE KEY UPDATE `status` = 'BOARDED', `updated_at` = NOW();

-- 3d. IN_PROGRESS departure: 1 confirmed booking, 2 BOARDED
INSERT INTO `booking` (`account_id`, `created_at`, `status`, `tour_departure_id`, `client_key`)
SELECT @customer_u1, DATE_SUB(NOW(6), INTERVAL 7 DAY), 'CONFIRMED', @dep_inprog, 'hdv-demo-inprog-bk-1'
WHERE NOT EXISTS (SELECT 1 FROM `booking` WHERE `client_key` = 'hdv-demo-inprog-bk-1');
SET @bk_inprog = (SELECT `id` FROM `booking` WHERE `client_key` = 'hdv-demo-inprog-bk-1' LIMIT 1);

INSERT INTO `booking_reservation` (`booking_id`, `departure_id`, `departure_at`, `seats`, `status`, `expires_at`, `created_at`, `updated_at`)
VALUES (@bk_inprog, @dep_inprog, DATE_SUB(NOW(6), INTERVAL 2 HOUR), 2, 'PAID', DATE_SUB(NOW(6), INTERVAL 1 DAY), DATE_SUB(NOW(6), INTERVAL 7 DAY), NOW(6))
ON DUPLICATE KEY UPDATE `status` = 'PAID', `updated_at` = NOW(6);

INSERT INTO `customer` (`address`, `booking_type`, `birthdate`, `full_name`, `gender`, `status`, `booking_id`)
SELECT 'Quận 1, TP.HCM', 'ADULT', '1990-07-08', 'Lý Gia Huy', 1, 'TRAVELING', @bk_inprog
WHERE NOT EXISTS (SELECT 1 FROM `customer` WHERE `booking_id` = @bk_inprog AND `full_name` = 'Lý Gia Huy');
INSERT INTO `customer` (`address`, `booking_type`, `birthdate`, `full_name`, `gender`, `status`, `booking_id`)
SELECT 'Quận 1, TP.HCM', 'ADULT', '1991-08-19', 'Bùi Ngọc Lan', 0, 'TRAVELING', @bk_inprog
WHERE NOT EXISTS (SELECT 1 FROM `customer` WHERE `booking_id` = @bk_inprog AND `full_name` = 'Bùi Ngọc Lan');

INSERT INTO `departure_attendance` (`departure_id`, `customer_id`, `status`, `updated_at`, `updated_by`, `note`)
SELECT @dep_inprog, c.`id`, 'BOARDED', DATE_SUB(NOW(), INTERVAL 2 HOUR), @hdv_an_id, 'Lên xe đúng giờ'
FROM `customer` c WHERE c.`booking_id` = @bk_inprog
ON DUPLICATE KEY UPDATE `status` = 'BOARDED';

-- 3e. AWAITING_CLOSEOUT departure: 1 confirmed booking (RETURNED) + SUBMITTED trip report
INSERT INTO `booking` (`account_id`, `created_at`, `status`, `tour_departure_id`, `client_key`)
SELECT @customer_u2, DATE_SUB(NOW(6), INTERVAL 9 DAY), 'CONFIRMED', @dep_await, 'hdv-demo-await-bk-1'
WHERE NOT EXISTS (SELECT 1 FROM `booking` WHERE `client_key` = 'hdv-demo-await-bk-1');
SET @bk_await = (SELECT `id` FROM `booking` WHERE `client_key` = 'hdv-demo-await-bk-1' LIMIT 1);

INSERT INTO `booking_reservation` (`booking_id`, `departure_id`, `departure_at`, `seats`, `status`, `expires_at`, `created_at`, `updated_at`)
VALUES (@bk_await, @dep_await, DATE_SUB(NOW(6), INTERVAL 3 DAY), 2, 'PAID', DATE_SUB(NOW(6), INTERVAL 4 DAY), DATE_SUB(NOW(6), INTERVAL 9 DAY), NOW(6))
ON DUPLICATE KEY UPDATE `status` = 'PAID', `updated_at` = NOW(6);

INSERT INTO `customer` (`address`, `booking_type`, `birthdate`, `full_name`, `gender`, `status`, `booking_id`)
SELECT 'Quận 3, TP.HCM', 'ADULT', '1988-02-12', 'Huỳnh Tấn Phát', 1, 'COMPLETE', @bk_await
WHERE NOT EXISTS (SELECT 1 FROM `customer` WHERE `booking_id` = @bk_await AND `full_name` = 'Huỳnh Tấn Phát');
INSERT INTO `customer` (`address`, `booking_type`, `birthdate`, `full_name`, `gender`, `status`, `booking_id`)
SELECT 'Quận 3, TP.HCM', 'ADULT', '1989-04-25', 'Ngô Thanh Thảo', 0, 'COMPLETE', @bk_await
WHERE NOT EXISTS (SELECT 1 FROM `customer` WHERE `booking_id` = @bk_await AND `full_name` = 'Ngô Thanh Thảo');

INSERT INTO `departure_attendance` (`departure_id`, `customer_id`, `status`, `updated_at`, `updated_by`, `note`)
SELECT @dep_await, c.`id`, 'RETURNED', DATE_SUB(NOW(), INTERVAL 8 HOUR), @hdv_binh_id, 'Đã trả khách đủ'
FROM `customer` c WHERE c.`booking_id` = @bk_await
ON DUPLICATE KEY UPDATE `status` = 'RETURNED';

INSERT INTO `departure_trip_report` (`departure_id`, `guide_id`, `status`, `summary`, `incident_note`, `handover_note`, `submitted_at`, `reviewed_by`, `reviewed_at`, `admin_comment`)
VALUES (@dep_await, @hdv_binh_id, 'SUBMITTED', 'Đoàn hoàn thành 100% lịch trình, khách hài lòng về khách sạn và bữa ăn.', 'Mưa nhẹ buổi chiều ngày 2, đã linh hoạt điều chỉnh giờ tham quan.', 'Đã bàn giao toàn bộ hóa đơn chi phí đoàn cho điều hành.', DATE_SUB(NOW(), INTERVAL 2 HOUR), NULL, NULL, NULL)
ON DUPLICATE KEY UPDATE `status` = 'SUBMITTED', `submitted_at` = VALUES(`submitted_at`);

-- 3f. COMPLETED departure: mixed attendance (RETURNED, SEPARATED, NO_SHOW) + APPROVED report
INSERT INTO `booking` (`account_id`, `created_at`, `status`, `tour_departure_id`, `client_key`)
SELECT @customer_u1, DATE_SUB(NOW(6), INTERVAL 20 DAY), 'CONFIRMED', @dep_comp, 'hdv-demo-comp-bk-1'
WHERE NOT EXISTS (SELECT 1 FROM `booking` WHERE `client_key` = 'hdv-demo-comp-bk-1');
SET @bk_comp_1 = (SELECT `id` FROM `booking` WHERE `client_key` = 'hdv-demo-comp-bk-1' LIMIT 1);

INSERT INTO `booking_reservation` (`booking_id`, `departure_id`, `departure_at`, `seats`, `status`, `expires_at`, `created_at`, `updated_at`)
VALUES (@bk_comp_1, @dep_comp, DATE_SUB(NOW(6), INTERVAL 10 DAY), 3, 'PAID', DATE_SUB(NOW(6), INTERVAL 15 DAY), DATE_SUB(NOW(6), INTERVAL 20 DAY), NOW(6))
ON DUPLICATE KEY UPDATE `status` = 'PAID', `updated_at` = NOW(6);

INSERT INTO `customer` (`address`, `booking_type`, `birthdate`, `full_name`, `gender`, `status`, `booking_id`)
SELECT 'Quận 7, TP.HCM', 'ADULT', '1986-01-15', 'Đặng Văn Cường', 1, 'COMPLETE', @bk_comp_1
WHERE NOT EXISTS (SELECT 1 FROM `customer` WHERE `booking_id` = @bk_comp_1 AND `full_name` = 'Đặng Văn Cường');
INSERT INTO `customer` (`address`, `booking_type`, `birthdate`, `full_name`, `gender`, `status`, `booking_id`)
SELECT 'Quận 7, TP.HCM', 'ADULT', '1987-06-30', 'Trương Mỹ Linh', 0, 'COMPLETE', @bk_comp_1
WHERE NOT EXISTS (SELECT 1 FROM `customer` WHERE `booking_id` = @bk_comp_1 AND `full_name` = 'Trương Mỹ Linh');
INSERT INTO `customer` (`address`, `booking_type`, `birthdate`, `full_name`, `gender`, `status`, `booking_id`)
SELECT 'Quận 7, TP.HCM', 'ADULT', '1993-10-10', 'Hoàng Đức Thịnh', 1, 'BOOKED', @bk_comp_1
WHERE NOT EXISTS (SELECT 1 FROM `customer` WHERE `booking_id` = @bk_comp_1 AND `full_name` = 'Hoàng Đức Thịnh');

SET @c_comp_1 = (SELECT `id` FROM `customer` WHERE `booking_id` = @bk_comp_1 AND `full_name` = 'Đặng Văn Cường' LIMIT 1);
SET @c_comp_2 = (SELECT `id` FROM `customer` WHERE `booking_id` = @bk_comp_1 AND `full_name` = 'Trương Mỹ Linh' LIMIT 1);
SET @c_comp_3 = (SELECT `id` FROM `customer` WHERE `booking_id` = @bk_comp_1 AND `full_name` = 'Hoàng Đức Thịnh' LIMIT 1);

INSERT INTO `departure_attendance` (`departure_id`, `customer_id`, `status`, `updated_at`, `updated_by`, `note`)
VALUES
  (@dep_comp, @c_comp_1, 'RETURNED',  DATE_SUB(NOW(), INTERVAL 8 DAY),  @hdv_an_id, 'Hoàn thành chuyến đi'),
  (@dep_comp, @c_comp_2, 'SEPARATED', DATE_SUB(NOW(), INTERVAL 8 DAY),  @hdv_an_id, 'Khách xin tách đoàn sớm tại điểm cuối, đã ký xác nhận'),
  (@dep_comp, @c_comp_3, 'NO_SHOW',   DATE_SUB(NOW(), INTERVAL 10 DAY), @hdv_an_id, 'Khách không có mặt tại điểm đón')
ON DUPLICATE KEY UPDATE `status` = VALUES(`status`), `note` = VALUES(`note`);

INSERT INTO `departure_trip_report` (`departure_id`, `guide_id`, `status`, `summary`, `incident_note`, `handover_note`, `submitted_at`, `reviewed_by`, `reviewed_at`, `admin_comment`)
VALUES (@dep_comp, @hdv_an_id, 'APPROVED', 'Chuyến đi kết thúc đúng kế hoạch. 1 khách vắng mặt lúc khởi hành, 1 khách tách đoàn có xác nhận.', NULL, 'Đã hoàn tất bàn giao chứng từ.', DATE_SUB(NOW(), INTERVAL 8 DAY), @admin_id, DATE_SUB(NOW(), INTERVAL 8 DAY), 'Đã duyệt báo cáo và chốt chuyến.')
ON DUPLICATE KEY UPDATE `status` = 'APPROVED';

-- 3g. Operation event for DECLINED departure
INSERT INTO `departure_operation_event` (`departure_id`, `actor_id`, `action`, `note`, `created_at`)
SELECT @dep_decl, @hdv_binh_id, 'GUIDE_DECLINED', 'Trùng lịch công việc gia đình đột xuất', DATE_SUB(NOW(), INTERVAL 1 HOUR)
WHERE NOT EXISTS (
  SELECT 1 FROM `departure_operation_event`
  WHERE `departure_id` = @dep_decl AND `action` = 'GUIDE_DECLINED'
);

-- 3h. Complete invoices, payments & price snapshots for HDV demo bookings (idempotent)
INSERT INTO `booking_price_snapshot` (`booking_id`, `price_id`, `adult_price`, `child_price`, `toddler_price`, `infant_price`, `single_supplement_price`, `total_amount`, `currency`, `snapshot_at`)
VALUES
  (@bk_board_1, 1, 8490000.00, 6390000.00, 0.00, 500000.00, 1500000.00, 14880000, 'VND', DATE_SUB(NOW(6), INTERVAL 5 DAY)),
  (@bk_board_2, 1, 8490000.00, 6390000.00, 0.00, 500000.00, 1500000.00, 16980000, 'VND', DATE_SUB(NOW(6), INTERVAL 4 DAY)),
  (@bk_inprog,  2, 3290000.00, 2300000.00, 0.00, 300000.00, 800000.00,   6580000, 'VND', DATE_SUB(NOW(6), INTERVAL 7 DAY)),
  (@bk_await,   2, 3290000.00, 2300000.00, 0.00, 300000.00, 800000.00,   6580000, 'VND', DATE_SUB(NOW(6), INTERVAL 9 DAY)),
  (@bk_comp_1,  1, 8490000.00, 6390000.00, 0.00, 500000.00, 1500000.00, 25470000, 'VND', DATE_SUB(NOW(6), INTERVAL 20 DAY))
ON DUPLICATE KEY UPDATE `total_amount` = VALUES(`total_amount`);

INSERT INTO `invoice` (`account_id`, `booking_id`, `day_of_pay`, `pay_method_id`, `status`, `total_booking_tour_expense`)
VALUES
  (@customer_u1, @bk_board_1, DATE_SUB(NOW(6), INTERVAL 5 DAY),  1, 'PAID', 14880000),
  (@customer_u2, @bk_board_2, DATE_SUB(NOW(6), INTERVAL 4 DAY),  1, 'PAID', 16980000),
  (@customer_u1, @bk_inprog,  DATE_SUB(NOW(6), INTERVAL 7 DAY),  1, 'PAID',  6580000),
  (@customer_u2, @bk_await,   DATE_SUB(NOW(6), INTERVAL 9 DAY),  1, 'PAID',  6580000),
  (@customer_u1, @bk_comp_1,  DATE_SUB(NOW(6), INTERVAL 20 DAY), 1, 'PAID', 25470000)
ON DUPLICATE KEY UPDATE `status` = 'PAID', `total_booking_tour_expense` = VALUES(`total_booking_tour_expense`);
