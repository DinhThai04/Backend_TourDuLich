-- ============================================================
-- Consolidated Schema: sgu_order (49 tables)
-- Service: order-service (booking + payment + invoice + notification + reporting/audit)
-- Sources: sgu_booking.sql + sgu_payment.sql + sgu_invoice.sql
--          + sgu_notification.sql + sgu_reporting.sql
--          + 004_travel_operations.sql + V007, V008, V012, V013, V015, V017, V019, V020
--          + sgu_notification.sql mail_template seed + static & HDV demo seed rows + invoices
-- Zero cross-schema foreign keys or cross-schema SQL.
-- ============================================================

CREATE DATABASE IF NOT EXISTS `sgu_order`
  CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE `sgu_order`;

SET NAMES utf8mb4;
SET @sgu_previous_fk = @@SESSION.foreign_key_checks;
SET FOREIGN_KEY_CHECKS = 0;

-- ============================================================
-- 1. BOOKING & DEPARTURE OPERATIONS (19 tables)
-- ============================================================
CREATE TABLE IF NOT EXISTS `booking` (
  `id` INT NOT NULL AUTO_INCREMENT,
  `account_id` INT NOT NULL, -- logical ref to sgu_auth.users(id)
  `created_at` DATETIME(6) NOT NULL,
  `status` ENUM('PENDING_PAYMENT','CONFIRMED','CANCELLED','EXPIRED') NOT NULL,
  `tour_departure_id` INT NOT NULL, -- logical ref to sgu_catalog.tour_departure(id)
  `client_key` VARCHAR(80) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_booking_client_key` (`client_key`),
  KEY `ix_booking_account` (`account_id`,`id`),
  KEY `ix_booking_departure` (`tour_departure_id`),
  KEY `ix_booking_report_day` (`created_at`,`status`) -- 004
) ENGINE=InnoDB AUTO_INCREMENT=7 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `customer` (
  `id` INT NOT NULL AUTO_INCREMENT,
  `address` VARCHAR(255) DEFAULT NULL,
  `booking_type` ENUM('ADULT','CHILD','TODDLER','INFANT') NOT NULL,
  `birthdate` DATE NOT NULL,
  `full_name` VARCHAR(255) NOT NULL,
  `gender` BIT(1) DEFAULT NULL,
  `status` ENUM('BOOKED','TRAVELING','COMPLETE') NOT NULL,
  `booking_id` INT NOT NULL,
  `guardian_name` VARCHAR(100) DEFAULT NULL, -- V012
  `guardian_phone` VARCHAR(11) DEFAULT NULL, -- V012
  PRIMARY KEY (`id`),
  KEY `FK5jbtn85xnytplih1fv7fm8n25` (`booking_id`),
  CONSTRAINT `FK5jbtn85xnytplih1fv7fm8n25` FOREIGN KEY (`booking_id`) REFERENCES `booking` (`id`)
) ENGINE=InnoDB AUTO_INCREMENT=9 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `booking_price_snapshot` (
  `booking_id` INT NOT NULL,
  `price_id` BIGINT NOT NULL, -- logical ref to sgu_catalog.prices(id)
  `adult_price` DECIMAL(15,2) NOT NULL,
  `child_price` DECIMAL(15,2) NOT NULL,
  `toddler_price` DECIMAL(15,2) NOT NULL,
  `infant_price` DECIMAL(15,2) NOT NULL,
  `single_supplement_price` DECIMAL(15,2) NOT NULL DEFAULT 0.00,
  `total_amount` DECIMAL(19,0) NOT NULL,
  `currency` VARCHAR(3) NOT NULL DEFAULT 'VND',
  `snapshot_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`booking_id`),
  KEY `ix_snapshot_price` (`price_id`),
  CONSTRAINT `fk_snapshot_booking` FOREIGN KEY (`booking_id`) REFERENCES `booking` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `booking_change` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `client_key` VARCHAR(80) NOT NULL,
  `booking_id` INT NOT NULL,
  `account_id` INT NOT NULL,
  `kind` VARCHAR(20) NOT NULL,
  `shop_change_id` BIGINT DEFAULT NULL,
  `source_departure_id` INT NOT NULL,
  `target_departure_id` INT NOT NULL,
  `source_departure_at` DATETIME(6) NOT NULL,
  `source_return_at` DATETIME(6) NOT NULL,
  `target_departure_at` DATETIME(6) NOT NULL,
  `target_return_at` DATETIME(6) NOT NULL,
  `status` VARCHAR(30) NOT NULL,
  `active_key` TINYINT DEFAULT 1,
  `version` BIGINT NOT NULL DEFAULT 0,
  `reason` VARCHAR(1000) NOT NULL,
  `requested_by` INT NOT NULL,
  `created_at` DATETIME(6) NOT NULL,
  `updated_at` DATETIME(6) NOT NULL,
  `consent_source` VARCHAR(30) DEFAULT NULL,
  `consent_note` VARCHAR(1000) DEFAULT NULL,
  `refund_requested` TINYINT(1) NOT NULL DEFAULT 0,
  `applied_at` DATETIME(6) DEFAULT NULL,
  `refund_amount` DECIMAL(19,0) DEFAULT NULL,
  `refund_reference` VARCHAR(191) DEFAULT NULL,
  `refund_recorded_by` INT DEFAULT NULL,
  `refund_recorded_at` DATETIME(6) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `client_key` (`client_key`),
  UNIQUE KEY `uq_active_booking_change` (`booking_id`,`active_key`),
  UNIQUE KEY `uq_booking_refund_reference` (`refund_reference`),
  KEY `ix_booking_change_account` (`account_id`,`id`),
  KEY `ix_booking_change_shop` (`shop_change_id`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `booking_change_event` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `booking_change_id` BIGINT NOT NULL,
  `actor_id` INT NOT NULL,
  `action` VARCHAR(40) NOT NULL,
  `note` VARCHAR(1000) NOT NULL,
  `created_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `ix_booking_change_event` (`booking_change_id`,`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `departure_change` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `client_key` VARCHAR(36) NOT NULL,
  `source_departure_id` INT NOT NULL,
  `target_departure_id` INT NOT NULL,
  `reason_code` VARCHAR(40) NOT NULL,
  `reason` VARCHAR(1000) NOT NULL,
  `evidence` VARCHAR(1000) NOT NULL,
  `response_deadline` DATETIME(6) NOT NULL,
  `status` VARCHAR(20) NOT NULL DEFAULT 'OPEN',
  `created_by` INT NOT NULL,
  `created_at` DATETIME(6) NOT NULL,
  `completed_at` DATETIME(6) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `client_key` (`client_key`),
  KEY `ix_departure_change_source` (`source_departure_id`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `booking_reservation` (
  `booking_id` INT NOT NULL,
  `departure_id` INT NOT NULL, -- logical ref to sgu_catalog.tour_departure(id)
  `departure_at` DATETIME(6) NOT NULL,
  `seats` INT NOT NULL,
  `status` VARCHAR(20) NOT NULL,
  `expires_at` DATETIME(6) NOT NULL,
  `reminder_one_at` DATETIME(6) DEFAULT NULL,
  `reminder_two_at` DATETIME(6) DEFAULT NULL,
  `cancel_reason` VARCHAR(40) DEFAULT NULL,
  `created_at` DATETIME(6) NOT NULL,
  `updated_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`booking_id`),
  KEY `fk_reservation_departure` (`departure_id`),
  KEY `ix_reservation_expiry` (`status`,`expires_at`,`departure_id`),
  CONSTRAINT `fk_reservation_booking` FOREIGN KEY (`booking_id`) REFERENCES `booking` (`id`),
  CONSTRAINT `ck_reservation_seats` CHECK (`seats` > 0),
  CONSTRAINT `ck_reservation_status` CHECK (`status` IN ('HELD','CHECKOUT','PAID','EXPIRED','CANCELLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- V007 + V017
CREATE TABLE IF NOT EXISTS `booking_pickup_snapshot` (
  `booking_id` INT NOT NULL,
  `departure_id` INT NOT NULL,
  `address` VARCHAR(300) NOT NULL,
  `landmark` VARCHAR(300) DEFAULT NULL,
  `arrival_time` TIME DEFAULT NULL,
  `directions_url` VARCHAR(1000) DEFAULT NULL,
  `confirmed_at` DATETIME NOT NULL,
  `meeting_point_id` CHAR(64) NULL, -- V017
  PRIMARY KEY (`booking_id`),
  CONSTRAINT `fk_pickup_booking` FOREIGN KEY (`booking_id`) REFERENCES `booking` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- V007 + V012 + V015
CREATE TABLE IF NOT EXISTS `departure_manifest` (
  `departure_id` INT NOT NULL,
  `completed_at` DATETIME DEFAULT NULL,
  `completed_by` INT DEFAULT NULL,
  `closeout_note` VARCHAR(500) DEFAULT NULL,
  `outcome` VARCHAR(40) DEFAULT NULL, -- V012
  `actual_departure_at` DATETIME(6) NULL, -- V015
  `confirmed_by` INT NULL, -- V015
  PRIMARY KEY (`departure_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- V007 + V012 + V020
CREATE TABLE IF NOT EXISTS `departure_attendance` (
  `departure_id` INT NOT NULL,
  `customer_id` INT NOT NULL,
  `status` VARCHAR(20) NOT NULL,
  `updated_at` DATETIME NOT NULL,
  `updated_by` INT NOT NULL,
  `note` VARCHAR(500) DEFAULT NULL, -- V012
  `method` VARCHAR(16) NOT NULL DEFAULT 'MANUAL', -- V020: MANUAL|QR
  PRIMARY KEY (`departure_id`,`customer_id`),
  CONSTRAINT `fk_attendance_manifest` FOREIGN KEY (`departure_id`) REFERENCES `departure_manifest` (`departure_id`),
  CONSTRAINT `fk_attendance_customer` FOREIGN KEY (`customer_id`) REFERENCES `customer` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- V008 + V019
CREATE TABLE IF NOT EXISTS `departure_guide_assignment` (
  `departure_id` INT NOT NULL,
  `guide_account_id` INT NOT NULL, -- logical ref to sgu_auth.users(id)
  `assigned_by` INT NOT NULL,
  `assigned_at` DATETIME NOT NULL,
  `status` VARCHAR(20) NOT NULL DEFAULT 'ASSIGNED', -- V019: ASSIGNED|ACKNOWLEDGED|DECLINED
  `responded_at` DATETIME DEFAULT NULL,             -- V019
  `decline_reason` VARCHAR(500) DEFAULT NULL,       -- V019
  PRIMARY KEY (`departure_id`),
  INDEX `ix_guide_departures` (`guide_account_id`,`departure_id`),
  CONSTRAINT `fk_guide_manifest` FOREIGN KEY (`departure_id`) REFERENCES `departure_manifest` (`departure_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- V012
CREATE TABLE IF NOT EXISTS `departure_guide_lock` (
  `guide_id` INT NOT NULL,
  PRIMARY KEY (`guide_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- V012
CREATE TABLE IF NOT EXISTS `departure_operation_event` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `departure_id` INT NOT NULL,
  `actor_id` INT NOT NULL,
  `action` VARCHAR(40) NOT NULL,
  `note` VARCHAR(1000) DEFAULT NULL,
  `created_at` DATETIME NOT NULL,
  PRIMARY KEY (`id`),
  INDEX `ix_departure_operation_event` (`departure_id`,`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- V012
CREATE TABLE IF NOT EXISTS `departure_trip_report` (
  `departure_id` INT NOT NULL,
  `guide_id` INT NOT NULL,
  `status` VARCHAR(24) NOT NULL,
  `summary` VARCHAR(2000) NOT NULL,
  `incident_note` VARCHAR(1000) DEFAULT NULL,
  `handover_note` VARCHAR(1000) DEFAULT NULL,
  `submitted_at` DATETIME DEFAULT NULL,
  `reviewed_by` INT DEFAULT NULL,
  `reviewed_at` DATETIME DEFAULT NULL,
  `admin_comment` VARCHAR(500) DEFAULT NULL,
  PRIMARY KEY (`departure_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- V012
CREATE TABLE IF NOT EXISTS `departure_itinerary_progress` (
  `departure_id` INT NOT NULL,
  `itinerary_id` INT NOT NULL,
  `status` VARCHAR(24) NOT NULL,
  `actual_time` DATETIME DEFAULT NULL,
  `note` VARCHAR(500) DEFAULT NULL,
  `updated_by` INT NOT NULL,
  `updated_at` DATETIME NOT NULL,
  PRIMARY KEY (`departure_id`,`itinerary_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- V020: HDV incidents & in-app notifications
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

CREATE TABLE IF NOT EXISTS `booking_saga` (
  `id` VARCHAR(36) NOT NULL,
  `saga_type` VARCHAR(80) NOT NULL,
  `aggregate_id` VARCHAR(80) NOT NULL,
  `status` VARCHAR(30) NOT NULL,
  `current_step` VARCHAR(120) NOT NULL,
  `payload` JSON NOT NULL,
  `attempts` INT NOT NULL DEFAULT 0,
  `last_error` VARCHAR(1000) DEFAULT NULL,
  `created_at` DATETIME(6) NOT NULL,
  `updated_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_saga_aggregate` (`aggregate_id`),
  KEY `idx_saga_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `booking_outbox` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `event_id` VARCHAR(36) NOT NULL,
  `event_type` VARCHAR(120) NOT NULL,
  `aggregate_type` VARCHAR(80) NOT NULL,
  `aggregate_id` VARCHAR(80) NOT NULL,
  `aggregate_version` INT NOT NULL,
  `correlation_id` VARCHAR(80) DEFAULT NULL,
  `causation_id` VARCHAR(80) DEFAULT NULL,
  `payload` JSON NOT NULL,
  `status` VARCHAR(20) NOT NULL DEFAULT 'PENDING',
  `attempts` INT NOT NULL DEFAULT 0,
  `available_at` DATETIME(6) NOT NULL,
  `published_at` DATETIME(6) DEFAULT NULL,
  `last_error` VARCHAR(1000) DEFAULT NULL,
  `created_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_outbox_event_id` (`event_id`),
  KEY `idx_outbox_status_available` (`status`,`available_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `booking_inbox` (
  `consumer` VARCHAR(120) NOT NULL,
  `event_id` VARCHAR(36) NOT NULL,
  `event_type` VARCHAR(120) NOT NULL,
  `received_at` DATETIME(6) NOT NULL,
  `processed_at` DATETIME(6) DEFAULT NULL,
  PRIMARY KEY (`consumer`,`event_id`),
  KEY `idx_inbox_unprocessed` (`processed_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `booking_dead_letter` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `message_id` VARCHAR(100) NOT NULL,
  `event_type` VARCHAR(100) NOT NULL,
  `payload` LONGTEXT,
  `error` TEXT,
  `created_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `ix_booking_dlq_msg` (`message_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ============================================================
-- 2. PAYMENT (8 tables)
-- ============================================================
CREATE TABLE IF NOT EXISTS `payment` (
  `id` INT NOT NULL AUTO_INCREMENT,
  `method` INT DEFAULT NULL,
  `account_id` INT NOT NULL, -- logical ref to sgu_auth.users(id)
  `booking_id` INT NOT NULL,
  `day_of_pay` DATETIME(6) NOT NULL,
  `pay_method_id` INT NOT NULL,
  `status` ENUM('PENDING','UNPAID','PAID','REFUNDED') NOT NULL,
  `total_booking_tour_expense` DECIMAL(19,0) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `ix_payment_booking` (`booking_id`,`status`),
  KEY `ix_payment_report_day` (`day_of_pay`,`status`) -- 004
) ENGINE=InnoDB AUTO_INCREMENT=4 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `vnpay_transaction` (
  `txn_ref` VARCHAR(32) NOT NULL,
  `account_id` INT NOT NULL,
  `amount_vnd` BIGINT NOT NULL,
  `booking_id` INT NOT NULL,
  `created_at` DATETIME(6) NOT NULL,
  `expires_at` DATETIME(6) NOT NULL,
  `status` VARCHAR(16) NOT NULL,
  `transaction_no` VARCHAR(255) DEFAULT NULL,
  PRIMARY KEY (`txn_ref`),
  KEY `idx_vnpay_booking` (`booking_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `momo_transaction` (
  `order_id` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `request_id` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `booking_id` INT NOT NULL,
  `account_id` INT NOT NULL,
  `amount_vnd` BIGINT NOT NULL,
  `status` VARCHAR(16) NOT NULL,
  `created_at` DATETIME(6) NOT NULL,
  `expires_at` DATETIME(6) NOT NULL,
  `trans_id` BIGINT DEFAULT NULL,
  `result_code` INT DEFAULT NULL,
  PRIMARY KEY (`order_id`),
  UNIQUE KEY `ux_momo_request` (`request_id`),
  KEY `ix_momo_booking` (`booking_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `payment_reconciliation` (
  `txn_ref` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `booking_id` INT NOT NULL,
  `reason` VARCHAR(100) NOT NULL,
  `status` VARCHAR(20) NOT NULL DEFAULT 'OPEN',
  `provider_paid_at` DATETIME(6) NOT NULL,
  `amount_vnd` BIGINT NOT NULL,
  `created_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`txn_ref`),
  KEY `ix_reconciliation_status` (`status`,`created_at`),
  KEY `ix_reconciliation_booking` (`booking_id`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `payment_reconciliation_event` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `txn_ref` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `booking_id` INT NOT NULL,
  `actor_id` BIGINT NOT NULL,
  `action` VARCHAR(24) NOT NULL,
  `amount_vnd` BIGINT NOT NULL,
  `reference` VARCHAR(100) NOT NULL,
  `note` VARCHAR(1000) NOT NULL,
  `created_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `ux_reconciliation_action_reference` (`action`,`reference`),
  KEY `ix_reconciliation_event_txn` (`txn_ref`,`id`),
  KEY `ix_reconciliation_event_actor` (`actor_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `payment_saga` (
  `id` VARCHAR(36) NOT NULL,
  `saga_type` VARCHAR(80) NOT NULL,
  `aggregate_id` VARCHAR(80) NOT NULL,
  `status` VARCHAR(30) NOT NULL,
  `current_step` VARCHAR(120) NOT NULL,
  `payload` JSON NOT NULL,
  `attempts` INT NOT NULL DEFAULT 0,
  `last_error` VARCHAR(1000) DEFAULT NULL,
  `created_at` DATETIME(6) NOT NULL,
  `updated_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_saga_aggregate` (`aggregate_id`),
  KEY `idx_saga_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `payment_outbox` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `event_id` VARCHAR(36) NOT NULL,
  `event_type` VARCHAR(120) NOT NULL,
  `aggregate_type` VARCHAR(80) NOT NULL,
  `aggregate_id` VARCHAR(80) NOT NULL,
  `aggregate_version` INT NOT NULL,
  `correlation_id` VARCHAR(80) DEFAULT NULL,
  `causation_id` VARCHAR(80) DEFAULT NULL,
  `payload` JSON NOT NULL,
  `status` VARCHAR(20) NOT NULL DEFAULT 'PENDING',
  `attempts` INT NOT NULL DEFAULT 0,
  `available_at` DATETIME(6) NOT NULL,
  `published_at` DATETIME(6) DEFAULT NULL,
  `last_error` VARCHAR(1000) DEFAULT NULL,
  `created_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_outbox_event_id` (`event_id`),
  KEY `idx_outbox_status_available` (`status`,`available_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `payment_inbox` (
  `consumer` VARCHAR(120) NOT NULL,
  `event_id` VARCHAR(36) NOT NULL,
  `event_type` VARCHAR(120) NOT NULL,
  `received_at` DATETIME(6) NOT NULL,
  `processed_at` DATETIME(6) DEFAULT NULL,
  PRIMARY KEY (`consumer`,`event_id`),
  KEY `idx_inbox_unprocessed` (`processed_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ============================================================
-- 3. INVOICE (4 tables)
-- ============================================================
CREATE TABLE IF NOT EXISTS `invoice` (
  `id` INT NOT NULL AUTO_INCREMENT,
  `account_id` INT NOT NULL, -- logical ref to sgu_auth.users(id)
  `booking_id` INT NOT NULL,
  `day_of_pay` DATETIME(6) NOT NULL,
  `pay_method_id` INT NOT NULL,
  `status` ENUM('PAID','PENDING','REFUNDED') NOT NULL,
  `total_booking_tour_expense` DECIMAL(19,0) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_invoice_booking` (`booking_id`),
  KEY `ix_invoice_account` (`account_id`,`id`)
) ENGINE=InnoDB AUTO_INCREMENT=4 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `invoice_outbox` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `event_id` VARCHAR(36) NOT NULL,
  `event_type` VARCHAR(120) NOT NULL,
  `aggregate_type` VARCHAR(80) NOT NULL,
  `aggregate_id` VARCHAR(80) NOT NULL,
  `aggregate_version` INT NOT NULL,
  `correlation_id` VARCHAR(80) DEFAULT NULL,
  `causation_id` VARCHAR(80) DEFAULT NULL,
  `payload` JSON NOT NULL,
  `status` VARCHAR(20) NOT NULL DEFAULT 'PENDING',
  `attempts` INT NOT NULL DEFAULT 0,
  `available_at` DATETIME(6) NOT NULL,
  `published_at` DATETIME(6) DEFAULT NULL,
  `last_error` VARCHAR(1000) DEFAULT NULL,
  `created_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_outbox_event_id` (`event_id`),
  KEY `idx_outbox_status_available` (`status`,`available_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `invoice_inbox` (
  `consumer` VARCHAR(120) NOT NULL,
  `event_id` VARCHAR(36) NOT NULL,
  `event_type` VARCHAR(120) NOT NULL,
  `received_at` DATETIME(6) NOT NULL,
  `processed_at` DATETIME(6) DEFAULT NULL,
  PRIMARY KEY (`consumer`,`event_id`),
  KEY `idx_inbox_unprocessed` (`processed_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `invoice_dead_letter` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `message_id` VARCHAR(100) NOT NULL,
  `event_type` VARCHAR(100) NOT NULL,
  `payload` LONGTEXT,
  `error` TEXT,
  `created_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `ix_invoice_dlq_msg` (`message_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ============================================================
-- 4. NOTIFICATION (7 tables)
-- ============================================================
CREATE TABLE IF NOT EXISTS `mail_outbox` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `event_key` VARCHAR(191) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `event_type` VARCHAR(40) NOT NULL,
  `source_service` VARCHAR(40) NOT NULL,
  `booking_id` INT DEFAULT NULL,
  `account_id` INT DEFAULT NULL,
  `recipient` VARCHAR(254) NOT NULL,
  `payload` LONGTEXT NOT NULL,
  `scheduled_at` DATETIME(6) NOT NULL,
  `status` VARCHAR(20) NOT NULL DEFAULT 'PENDING',
  `attempt_count` INT NOT NULL DEFAULT 0,
  `next_attempt_at` DATETIME(6) NOT NULL,
  `claim_token` VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL,
  `locked_until` DATETIME(6) DEFAULT NULL,
  `sent_at` DATETIME(6) DEFAULT NULL,
  `last_error` VARCHAR(500) DEFAULT NULL,
  `created_at` DATETIME(6) NOT NULL,
  `updated_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_mail_event` (`event_key`),
  KEY `ix_mail_due` (`status`,`next_attempt_at`,`scheduled_at`),
  KEY `ix_mail_lease` (`status`,`locked_until`),
  KEY `ix_mail_booking` (`booking_id`,`event_type`),
  CONSTRAINT `ck_mail_payload` CHECK (json_valid(`payload`)),
  CONSTRAINT `ck_mail_attempt` CHECK (`attempt_count` >= 0),
  CONSTRAINT `ck_mail_status` CHECK (`status` IN ('PENDING','CLAIMED','DISPATCHING','SENT','RETRY','FAILED','UNKNOWN','SKIPPED'))
) ENGINE=InnoDB AUTO_INCREMENT=2 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `mail_template` (
  `id` VARCHAR(36) NOT NULL,
  `code` VARCHAR(80) NOT NULL,
  `subject` VARCHAR(200) NOT NULL,
  `body_html` TEXT NOT NULL,
  `body_text` TEXT,
  `variables` JSON DEFAULT NULL,
  `created_at` DATETIME(6) NOT NULL,
  `updated_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_template_code` (`code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `mail_delivery_attempt` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `outbox_id` BIGINT NOT NULL,
  `attempt_no` INT NOT NULL,
  `status` VARCHAR(20) NOT NULL,
  `error` VARCHAR(1000) DEFAULT NULL,
  `sent_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_attempt_outbox` (`outbox_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `mail_suppression` (
  `email` VARCHAR(200) NOT NULL,
  `reason` VARCHAR(100) NOT NULL,
  `created_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`email`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `notification_outbox` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `event_id` VARCHAR(36) NOT NULL,
  `event_type` VARCHAR(120) NOT NULL,
  `aggregate_type` VARCHAR(80) NOT NULL,
  `aggregate_id` VARCHAR(80) NOT NULL,
  `aggregate_version` INT NOT NULL,
  `correlation_id` VARCHAR(80) DEFAULT NULL,
  `causation_id` VARCHAR(80) DEFAULT NULL,
  `payload` JSON NOT NULL,
  `status` VARCHAR(20) NOT NULL DEFAULT 'PENDING',
  `attempts` INT NOT NULL DEFAULT 0,
  `available_at` DATETIME(6) NOT NULL,
  `published_at` DATETIME(6) DEFAULT NULL,
  `last_error` VARCHAR(1000) DEFAULT NULL,
  `created_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_outbox_event_id` (`event_id`),
  KEY `idx_outbox_status_available` (`status`,`available_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `notification_inbox` (
  `consumer` VARCHAR(120) NOT NULL,
  `event_id` VARCHAR(36) NOT NULL,
  `event_type` VARCHAR(120) NOT NULL,
  `received_at` DATETIME(6) NOT NULL,
  `processed_at` DATETIME(6) DEFAULT NULL,
  PRIMARY KEY (`consumer`,`event_id`),
  KEY `idx_inbox_unprocessed` (`processed_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `notification_dead_letter` (
  `message_id` VARCHAR(36) NOT NULL,
  `event_type` VARCHAR(120) NOT NULL,
  `payload` LONGTEXT NOT NULL,
  `headers` JSON DEFAULT NULL,
  `error` VARCHAR(1000) NOT NULL,
  `attempts` INT NOT NULL DEFAULT 0,
  `created_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`message_id`),
  KEY `idx_notification_dlq_created` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ============================================================
-- 5. REPORTING & UNIFIED AUDIT (9 tables)
-- ============================================================
-- Superset operation_audit merging sgu_booking + sgu_reporting + V013.
-- NOTE: created_at MUST stay nullable (DATETIME(6) NULL) for ReportingEventProcessor non-admin events.
CREATE TABLE IF NOT EXISTS `operation_audit` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `actor_id` VARCHAR(80) NOT NULL,
  `action` VARCHAR(120) NOT NULL,
  `entity_type` VARCHAR(80) NOT NULL,
  `entity_id` VARCHAR(80) NOT NULL,
  `detail` JSON DEFAULT NULL,
  `correlation_id` VARCHAR(80) DEFAULT NULL,
  `causation_id` VARCHAR(80) DEFAULT NULL,
  `occurred_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  `actor_type` VARCHAR(16) DEFAULT NULL,      -- V013
  `actor_name` VARCHAR(160) DEFAULT NULL,     -- V013
  `actor_role` VARCHAR(100) DEFAULT NULL,     -- V013
  `action_group` VARCHAR(24) DEFAULT NULL,    -- V013
  `target_label` VARCHAR(160) DEFAULT NULL,   -- V013
  `summary` VARCHAR(240) DEFAULT NULL,        -- V013
  `reason` VARCHAR(1000) DEFAULT NULL,        -- V013
  `before_json` JSON DEFAULT NULL,            -- V013
  `after_json` JSON DEFAULT NULL,             -- V013
  `created_at` DATETIME(6) NULL DEFAULT CURRENT_TIMESTAMP(6), -- V013 (MUST stay nullable)
  PRIMARY KEY (`id`),
  KEY `idx_audit_actor` (`actor_id`),
  KEY `idx_audit_entity` (`entity_type`,`entity_id`),
  KEY `idx_audit_time` (`occurred_at`),
  KEY `ix_op_audit_created` (`created_at`),
  KEY `idx_audit_correlation` (`correlation_id`),
  KEY `ix_admin_audit_group` (`actor_type`,`action_group`,`created_at`) -- V013
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `ops_booking` (
  `booking_id` INT NOT NULL,
  `account_id` BIGINT NOT NULL,
  `departure_id` INT NOT NULL,
  `tour_id` INT NOT NULL,
  `tour_code` VARCHAR(40) DEFAULT NULL,
  `status` VARCHAR(20) NOT NULL,
  `seats` INT NOT NULL,
  `amount` BIGINT NOT NULL,
  `created_at` DATETIME(6) NOT NULL,
  `confirmed_at` DATETIME(6) DEFAULT NULL,
  `cancelled_at` DATETIME(6) DEFAULT NULL,
  `last_updated` DATETIME(6) NOT NULL,
  `refund_amount` BIGINT DEFAULT NULL,
  `refunded_at` DATETIME(6) DEFAULT NULL,
  PRIMARY KEY (`booking_id`),
  KEY `idx_ops_book_account` (`account_id`),
  KEY `idx_ops_book_departure` (`departure_id`),
  KEY `idx_ops_book_status` (`status`),
  KEY `idx_ops_book_time` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `ops_payment` (
  `payment_id` INT NOT NULL,
  `booking_id` INT NOT NULL,
  `account_id` BIGINT NOT NULL,
  `provider` VARCHAR(20) NOT NULL,
  `status` VARCHAR(20) NOT NULL,
  `amount` BIGINT NOT NULL,
  `txn_ref` VARCHAR(80) DEFAULT NULL,
  `paid_at` DATETIME(6) DEFAULT NULL,
  `created_at` DATETIME(6) NOT NULL,
  `refund_amount` BIGINT DEFAULT NULL,
  `refunded_at` DATETIME(6) DEFAULT NULL,
  PRIMARY KEY (`payment_id`),
  KEY `idx_ops_pay_booking` (`booking_id`),
  KEY `idx_ops_pay_account` (`account_id`),
  KEY `idx_ops_pay_status` (`status`),
  KEY `idx_ops_pay_time` (`paid_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `ops_refund` (
  `refund_id` VARCHAR(36) NOT NULL,
  `booking_id` INT NOT NULL,
  `source` VARCHAR(20) NOT NULL,
  `amount` BIGINT NOT NULL,
  `status` VARCHAR(20) NOT NULL,
  `refunded_at` DATETIME(6) NOT NULL,
  `created_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`refund_id`),
  KEY `idx_ops_refund_booking` (`booking_id`),
  KEY `idx_ops_refund_source` (`source`,`status`,`refunded_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `ops_invoice` (
  `invoice_id` INT NOT NULL,
  `booking_id` INT NOT NULL,
  `account_id` BIGINT NOT NULL,
  `status` VARCHAR(20) NOT NULL,
  `amount` BIGINT NOT NULL,
  `issued_at` DATETIME(6) NOT NULL,
  `paid_at` DATETIME(6) DEFAULT NULL,
  PRIMARY KEY (`invoice_id`),
  KEY `idx_ops_inv_booking` (`booking_id`),
  KEY `idx_ops_inv_account` (`account_id`),
  KEY `idx_ops_inv_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `ops_tour` (
  `tour_id` INT NOT NULL,
  `tour_code` VARCHAR(40) DEFAULT NULL,
  `departure_id` INT NOT NULL,
  `departure_date` DATETIME(6) NOT NULL,
  `capacity` INT DEFAULT NULL,
  `available_seats` INT DEFAULT NULL,
  `operational_status` VARCHAR(20) DEFAULT NULL,
  `booked_seats` INT DEFAULT 0,
  `held_seats` INT DEFAULT 0,
  `last_updated` DATETIME(6) NOT NULL,
  PRIMARY KEY (`tour_id`,`departure_id`),
  KEY `idx_ops_tour_date` (`departure_date`),
  KEY `idx_ops_tour_status` (`operational_status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `ops_user` (
  `user_id` BIGINT NOT NULL,
  `email` VARCHAR(200) DEFAULT NULL,
  `status` VARCHAR(20) NOT NULL,
  `role` VARCHAR(80) DEFAULT NULL,
  `total_bookings` INT DEFAULT 0,
  `total_spent` BIGINT DEFAULT 0,
  `last_active` DATETIME(6) DEFAULT NULL,
  PRIMARY KEY (`user_id`),
  KEY `idx_ops_user_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `reporting_outbox` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `event_id` VARCHAR(36) NOT NULL,
  `event_type` VARCHAR(120) NOT NULL,
  `aggregate_type` VARCHAR(80) NOT NULL,
  `aggregate_id` VARCHAR(80) NOT NULL,
  `aggregate_version` INT NOT NULL,
  `correlation_id` VARCHAR(80) DEFAULT NULL,
  `causation_id` VARCHAR(80) DEFAULT NULL,
  `payload` JSON NOT NULL,
  `status` VARCHAR(20) NOT NULL DEFAULT 'PENDING',
  `attempts` INT NOT NULL DEFAULT 0,
  `available_at` DATETIME(6) NOT NULL,
  `published_at` DATETIME(6) DEFAULT NULL,
  `last_error` VARCHAR(1000) DEFAULT NULL,
  `created_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_outbox_event_id` (`event_id`),
  KEY `idx_outbox_status_available` (`status`,`available_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `reporting_inbox` (
  `consumer` VARCHAR(120) NOT NULL,
  `event_id` VARCHAR(36) NOT NULL,
  `event_type` VARCHAR(120) NOT NULL,
  `received_at` DATETIME(6) NOT NULL,
  `processed_at` DATETIME(6) DEFAULT NULL,
  PRIMARY KEY (`consumer`,`event_id`),
  KEY `idx_inbox_unprocessed` (`processed_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ============================================================
-- SEED DATA: mail_template (12 rows from sgu_notification.sql)
-- ============================================================
INSERT INTO `mail_template` (`id`,`code`,`subject`,`body_html`,`body_text`,`variables`,`created_at`,`updated_at`) VALUES
('a72c408b-2ba3-44fc-8ac3-54e202efc501','BOOKING_CREATED','Booking received: {{eventId}}','<p>Your booking request was received.</p><p>Reference: {{eventId}}</p>','Your booking request was received. Reference: {{eventId}}',NULL,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6)),
('a72c408b-2ba3-44fc-8ac3-54e202efc502','BOOKING_CONFIRMED','Booking confirmed: {{eventId}}','<p>Your booking is confirmed.</p><p>Reference: {{eventId}}</p>','Your booking is confirmed. Reference: {{eventId}}',NULL,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6)),
('a72c408b-2ba3-44fc-8ac3-54e202efc503','BOOKING_CANCELLED','Booking cancelled: {{eventId}}','<p>Your booking was cancelled.</p><p>Reference: {{eventId}}</p>','Your booking was cancelled. Reference: {{eventId}}',NULL,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6)),
('a72c408b-2ba3-44fc-8ac3-54e202efc504','BOOKING_EXPIRED','Booking expired: {{eventId}}','<p>Your booking hold expired.</p><p>Reference: {{eventId}}</p>','Your booking hold expired. Reference: {{eventId}}',NULL,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6)),
('a72c408b-2ba3-44fc-8ac3-54e202efc505','BOOKING_RESCHEDULED','Booking schedule updated: {{eventId}}','<p>Your booking schedule was updated.</p><p>Reference: {{eventId}}</p>','Your booking schedule was updated. Reference: {{eventId}}',NULL,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6)),
('a72c408b-2ba3-44fc-8ac3-54e202efc506','BOOKING_CHANGE_REQUESTED','Booking change requested: {{eventId}}','<p>A booking change was requested.</p><p>Reference: {{eventId}}</p>','A booking change was requested. Reference: {{eventId}}',NULL,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6)),
('a72c408b-2ba3-44fc-8ac3-54e202efc512','BOOKING_MAIL_REQUESTED','Booking mail requested: {{eventId}}','<p>Xin chào {{customerName}}, đơn hàng <b>{{bookingId}}</b> ({{tourTitle}}) đã được tạo.</p><p>Số lượng khách: {{passengers}}.</p>','Xin chào {{customerName}}, đơn hàng {{bookingId}} ({{tourTitle}}) đã được tạo. Số lượng khách: {{passengers}}.',NULL,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6)),
('a72c408b-2ba3-44fc-8ac3-54e202efc507','PAYMENT_CONFIRMED','Payment confirmed: {{eventId}}','<p>Your payment was confirmed.</p><p>Reference: {{eventId}}</p>','Your payment was confirmed. Reference: {{eventId}}',NULL,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6)),
('a72c408b-2ba3-44fc-8ac3-54e202efc508','PAYMENT_REFUNDED','Payment refunded: {{eventId}}','<p>Your payment refund was recorded.</p><p>Reference: {{eventId}}</p>','Your payment refund was recorded. Reference: {{eventId}}',NULL,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6)),
('a72c408b-2ba3-44fc-8ac3-54e202efc509','TOUR_DEPARTURE_CREATED','Tour departure available: {{eventId}}','<p>A tour departure is available.</p><p>Reference: {{eventId}}</p>','A tour departure is available. Reference: {{eventId}}',NULL,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6)),
('a72c408b-2ba3-44fc-8ac3-54e202efc510','TOUR_DEPARTURE_UPDATED','Tour departure updated: {{eventId}}','<p>A tour departure was updated.</p><p>Reference: {{eventId}}</p>','A tour departure was updated. Reference: {{eventId}}',NULL,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6)),
('a72c408b-2ba3-44fc-8ac3-54e202efc511','CUSTOM_NOTIFICATION','Notification: {{eventId}}','<p>{{body}}</p><p>Reference: {{eventId}}</p>','{{body}} Reference: {{eventId}}',NULL,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6));

-- ============================================================
-- SEED DATA: Static historical order records (zero cross-schema SQL)
-- ============================================================

-- booking (6 rows)
INSERT INTO `booking` (`id`,`account_id`,`created_at`,`status`,`tour_departure_id`) VALUES (1,1,CONVERT(0x323032362d31302d31312030393a32363a3330 USING utf8mb4),CONVERT(0x434f4e4649524d4544 USING utf8mb4),1);
INSERT INTO `booking` (`id`,`account_id`,`created_at`,`status`,`tour_departure_id`) VALUES (2,1,CONVERT(0x323032362d31302d31312030393a32393a3434 USING utf8mb4),CONVERT(0x434f4e4649524d4544 USING utf8mb4),1);
INSERT INTO `booking` (`id`,`account_id`,`created_at`,`status`,`tour_departure_id`) VALUES (3,1,CONVERT(0x323032362d31302d31312030393a35303a3434 USING utf8mb4),CONVERT(0x434f4e4649524d4544 USING utf8mb4),1);
INSERT INTO `booking` (`id`,`account_id`,`created_at`,`status`,`tour_departure_id`) VALUES (4,2,CONVERT(0x323032362d31302d31322030303a31363a3435 USING utf8mb4),CONVERT(0x43414e43454c4c4544 USING utf8mb4),1);
INSERT INTO `booking` (`id`,`account_id`,`created_at`,`status`,`tour_departure_id`) VALUES (5,2,CONVERT(0x323032362d31302d31322030303a31373a3239 USING utf8mb4),CONVERT(0x434f4e4649524d4544 USING utf8mb4),12);
INSERT INTO `booking` (`id`,`account_id`,`created_at`,`status`,`tour_departure_id`) VALUES (6,2,CONVERT(0x323032362d31302d31352030313a32333a3435 USING utf8mb4),CONVERT(0x434f4e4649524d4544 USING utf8mb4),22);

-- booking_price_snapshot (6 rows)
INSERT INTO `booking_price_snapshot` (`booking_id`,`price_id`,`adult_price`,`child_price`,`toddler_price`,`infant_price`,`single_supplement_price`,`total_amount`,`currency`,`snapshot_at`) VALUES (1,1,8490000.00,6390000.00,0.00,500000.00,1500000.00,14880000,'VND','2026-10-11 09:26:30');
INSERT INTO `booking_price_snapshot` (`booking_id`,`price_id`,`adult_price`,`child_price`,`toddler_price`,`infant_price`,`single_supplement_price`,`total_amount`,`currency`,`snapshot_at`) VALUES (2,1,8490000.00,6390000.00,0.00,500000.00,1500000.00,14880000,'VND','2026-10-11 09:29:44');
INSERT INTO `booking_price_snapshot` (`booking_id`,`price_id`,`adult_price`,`child_price`,`toddler_price`,`infant_price`,`single_supplement_price`,`total_amount`,`currency`,`snapshot_at`) VALUES (3,1,8490000.00,6390000.00,0.00,500000.00,1500000.00,8490000,'VND','2026-10-11 09:50:44');
INSERT INTO `booking_price_snapshot` (`booking_id`,`price_id`,`adult_price`,`child_price`,`toddler_price`,`infant_price`,`single_supplement_price`,`total_amount`,`currency`,`snapshot_at`) VALUES (4,1,8490000.00,6390000.00,0.00,500000.00,1500000.00,8490000,'VND','2026-10-12 00:16:45');
INSERT INTO `booking_price_snapshot` (`booking_id`,`price_id`,`adult_price`,`child_price`,`toddler_price`,`infant_price`,`single_supplement_price`,`total_amount`,`currency`,`snapshot_at`) VALUES (5,6,2890000.00,2050000.00,0.00,300000.00,650000.00,2890000,'VND','2026-10-12 00:17:29');
INSERT INTO `booking_price_snapshot` (`booking_id`,`price_id`,`adult_price`,`child_price`,`toddler_price`,`infant_price`,`single_supplement_price`,`total_amount`,`currency`,`snapshot_at`) VALUES (6,12,2050000.00,1537500.00,0.00,0.00,300000.00,2050000,'VND','2026-10-15 01:23:45');

-- customer (8 rows)
INSERT INTO `customer` (`id`,`address`,`booking_type`,`birthdate`,`full_name`,`gender`,`status`,`booking_id`) VALUES (1,CONVERT(0x313220c490c6b0e1bb9d6e672044656d6f USING utf8mb4),CONVERT(0x4144554c54 USING utf8mb4),CONVERT(0x323030302d30322d3131 USING utf8mb4),CONVERT(0x6162636162636164 USING utf8mb4),1,CONVERT(0x424f4f4b4544 USING utf8mb4),1);
INSERT INTO `customer` (`id`,`address`,`booking_type`,`birthdate`,`full_name`,`gender`,`status`,`booking_id`) VALUES (2,CONVERT(0x313220c490c6b0e1bb9d6e672044656d6f USING utf8mb4),CONVERT(0x4348494c44 USING utf8mb4),CONVERT(0x323031392d30352d3130 USING utf8mb4),CONVERT(0x626262626262 USING utf8mb4),0,CONVERT(0x424f4f4b4544 USING utf8mb4),1);
INSERT INTO `customer` (`id`,`address`,`booking_type`,`birthdate`,`full_name`,`gender`,`status`,`booking_id`) VALUES (3,CONVERT(0x313220c490c6b0e1bb9d6e672044656d6f USING utf8mb4),CONVERT(0x4144554c54 USING utf8mb4),CONVERT(0x323030302d30322d3034 USING utf8mb4),CONVERT(0x34353620616263 USING utf8mb4),1,CONVERT(0x424f4f4b4544 USING utf8mb4),2);
INSERT INTO `customer` (`id`,`address`,`booking_type`,`birthdate`,`full_name`,`gender`,`status`,`booking_id`) VALUES (4,CONVERT(0x313220c490c6b0e1bb9d6e672044656d6f USING utf8mb4),CONVERT(0x4348494c44 USING utf8mb4),CONVERT(0x323032302d31312d3139 USING utf8mb4),CONVERT(0x626262626262 USING utf8mb4),1,CONVERT(0x424f4f4b4544 USING utf8mb4),2);
INSERT INTO `customer` (`id`,`address`,`booking_type`,`birthdate`,`full_name`,`gender`,`status`,`booking_id`) VALUES (5,CONVERT(0x31323320616263 USING utf8mb4),CONVERT(0x4144554c54 USING utf8mb4),CONVERT(0x323030302d30322d3034 USING utf8mb4),CONVERT(0x61646d696e USING utf8mb4),1,CONVERT(0x424f4f4b4544 USING utf8mb4),3);
INSERT INTO `customer` (`id`,`address`,`booking_type`,`birthdate`,`full_name`,`gender`,`status`,`booking_id`) VALUES (6,CONVERT(0x31323320c490c6b0e1bb9d6e672044656d6f USING utf8mb4),CONVERT(0x4144554c54 USING utf8mb4),CONVERT(0x323030302d30352d3138 USING utf8mb4),CONVERT(0x7367752d64656d6f USING utf8mb4),1,CONVERT(0x424f4f4b4544 USING utf8mb4),4);
INSERT INTO `customer` (`id`,`address`,`booking_type`,`birthdate`,`full_name`,`gender`,`status`,`booking_id`) VALUES (7,CONVERT(0x343520c490c6b0e1bb9d6e672044656d6f USING utf8mb4),CONVERT(0x4144554c54 USING utf8mb4),CONVERT(0x323030302d30352d3138 USING utf8mb4),CONVERT(0x7367752d64656d6f USING utf8mb4),1,CONVERT(0x424f4f4b4544 USING utf8mb4),5);
INSERT INTO `customer` (`id`,`address`,`booking_type`,`birthdate`,`full_name`,`gender`,`status`,`booking_id`) VALUES (8,CONVERT(0x343520c490c6b0e1bb9d6e672044656d6f2041 USING utf8mb4),CONVERT(0x4144554c54 USING utf8mb4),CONVERT(0x323030302d30352d3131 USING utf8mb4),CONVERT(0x7367752d64656d6f USING utf8mb4),1,CONVERT(0x424f4f4b4544 USING utf8mb4),6);

-- booking_reservation (1 row)
INSERT INTO `booking_reservation` (`booking_id`,`departure_id`,`departure_at`,`seats`,`status`,`expires_at`,`reminder_one_at`,`reminder_two_at`,`cancel_reason`,`created_at`,`updated_at`) VALUES (6,22,CONVERT(0x323032362d31302d31372030373a30303a3030 USING utf8mb4),1,CONVERT(0x50414944 USING utf8mb4),CONVERT(0x323032362d31302d31352030313a33383a3435 USING utf8mb4),NULL,NULL,NULL,CONVERT(0x323032362d31302d31352030313a32333a3435 USING utf8mb4),CONVERT(0x323032362d31302d31352030313a32343a3534 USING utf8mb4));

-- invoice (3 rows)
INSERT INTO `invoice` (`id`,`account_id`,`booking_id`,`day_of_pay`,`pay_method_id`,`status`,`total_booking_tour_expense`) VALUES (1,1,3,CONVERT(0x323032362d31302d31312030393a35313a3336 USING utf8mb4),1,CONVERT(0x50414944 USING utf8mb4),8490000);
INSERT INTO `invoice` (`id`,`account_id`,`booking_id`,`day_of_pay`,`pay_method_id`,`status`,`total_booking_tour_expense`) VALUES (2,2,5,CONVERT(0x323032362d31302d31322030303a31383a3235 USING utf8mb4),1,CONVERT(0x50414944 USING utf8mb4),2890000);
INSERT INTO `invoice` (`id`,`account_id`,`booking_id`,`day_of_pay`,`pay_method_id`,`status`,`total_booking_tour_expense`) VALUES (3,2,6,CONVERT(0x323032362d31302d31352030313a32343a3437 USING utf8mb4),1,CONVERT(0x50414944 USING utf8mb4),2050000);

-- payment (3 rows)
INSERT INTO `payment` (`id`,`method`,`account_id`,`booking_id`,`day_of_pay`,`pay_method_id`,`status`,`total_booking_tour_expense`) VALUES (1,NULL,2,5,CONVERT(0x323032362d31302d31322030303a31383a3235 USING utf8mb4),1,CONVERT(0x50414944 USING utf8mb4),2890000);
INSERT INTO `payment` (`id`,`method`,`account_id`,`booking_id`,`day_of_pay`,`pay_method_id`,`status`,`total_booking_tour_expense`) VALUES (2,NULL,2,6,CONVERT(0x323032362d31302d31352030313a32343a3437 USING utf8mb4),1,CONVERT(0x50414944 USING utf8mb4),2050000);
INSERT INTO `payment` (`id`,`method`,`account_id`,`booking_id`,`day_of_pay`,`pay_method_id`,`status`,`total_booking_tour_expense`) VALUES (3,NULL,1,3,CONVERT(0x323032362d31302d31312030393a35313a3336 USING utf8mb4),1,CONVERT(0x50414944 USING utf8mb4),8490000);

-- vnpay_transaction (2 rows)
INSERT INTO `vnpay_transaction` (`txn_ref`,`account_id`,`amount_vnd`,`booking_id`,`created_at`,`expires_at`,`status`,`transaction_no`) VALUES (CONVERT(0x3237373565616437336364343431373561356334353362366166336132636235 USING utf8mb4),2,2050000,6,CONVERT(0x323032362d31302d31352030313a32343a3133 USING utf8mb4),CONVERT(0x323032362d31302d31352030313a33383a3435 USING utf8mb4),CONVERT(0x50414944 USING utf8mb4),CONVERT(0x3135373034373935 USING utf8mb4));
INSERT INTO `vnpay_transaction` (`txn_ref`,`account_id`,`amount_vnd`,`booking_id`,`created_at`,`expires_at`,`status`,`transaction_no`) VALUES (CONVERT(0x6136613335663836613362653466383361646266636265326237636536663933 USING utf8mb4),2,2890000,5,CONVERT(0x323032362d31302d31322030303a31373a3531 USING utf8mb4),CONVERT(0x323032362d31302d31322030303a33323a3531 USING utf8mb4),CONVERT(0x50414944 USING utf8mb4),CONVERT(0x3135373031353631 USING utf8mb4));

-- mail_outbox (1 row)
INSERT INTO `mail_outbox` (`id`,`event_key`,`event_type`,`source_service`,`booking_id`,`account_id`,`recipient`,`payload`,`scheduled_at`,`status`,`attempt_count`,`next_attempt_at`,`claim_token`,`locked_until`,`sent_at`,`last_error`,`created_at`,`updated_at`) VALUES (1,CONVERT(0x626f6f6b696e673a363a706169643a766e7061793a3237373565616437336364343431373561356334353362366166336132636235 USING utf8mb4),CONVERT(0x5041594d454e545f535543434545444544 USING utf8mb4),CONVERT(0x7061796d656e745f73657276696365 USING utf8mb4),6,2,CONVERT(0x6f776e65722e64656d6f407367752d746f75722e6578616d706c65 USING utf8mb4),CONVERT(0x7b2276657273696f6e223a312c22637573746f6d65724e616d65223a227367752d64656d6f222c22746f75725469746c65223a2248c3a0204ee1bb9969202d20486f61204cc6b0202d2054616d2043e1bb9163202d2048616e67204dc3ba61202d2042c3a16920c490c3ad6e68202d205472c3a06e6720416e222c226465706172747572654964223a32322c226465706172747572654174223a22323032362d31302d31375430373a30303a3030222c2270617373656e676572436f756e74223a312c22616d6f756e74566e64223a323035303030302c227472616e73616374696f6e526566223a223237373565616437336364343431373561356334353362366166336132636235222c22706169644174223a22323032362d31302d31355430313a32343a3437227d USING utf8mb4),CONVERT(0x323032362d31302d31352030313a32343a3534 USING utf8mb4),CONVERT(0x53454e54 USING utf8mb4),1,CONVERT(0x323032362d31302d31352030313a32353a3035 USING utf8mb4),NULL,NULL,CONVERT(0x323032362d31302d31352030313a32353a3130 USING utf8mb4),NULL,CONVERT(0x323032362d31302d31352030313a32343a3534 USING utf8mb4),CONVERT(0x323032362d31302d31352030313a32353a3130 USING utf8mb4));

-- ============================================================
-- SEED DATA: HDV Demo Operational Records + Complete Invoices (F-P2-16 fix)
-- Deterministic logical refs (zero cross-schema SQL):
--   Users (sgu_auth): 1=admin, 3=user1, 4=user2, 14=hdv_an, 15=hdv_binh
--   Departures (sgu_catalog): 9001=SCHED, 9002=BOARD, 9003=INPROG, 9004=AWAIT, 9005=COMP, 9006=DECL
--   Bookings: #7,#9,#11 (user1), #8,#10 (user2) — all CONFIRMED/PAID with invoices & payments
-- ============================================================
SET @admin_id    = 1;
SET @customer_u1 = 3;
SET @customer_u2 = 4;
SET @hdv_an_id   = 14;
SET @hdv_binh_id = 15;
SET @dep_sched   = 9001;
SET @dep_board   = 9002;
SET @dep_inprog  = 9003;
SET @dep_await   = 9004;
SET @dep_comp    = 9005;
SET @dep_decl    = 9006;

-- Manifests (6 rows)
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

-- Guide assignments (5 rows; SCHED intentionally unassigned)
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

-- Booking #7 (user1, BOARDING departure 9002, 1 Adult + 1 Child = 14,880,000 VND)
INSERT INTO `booking` (`id`, `account_id`, `created_at`, `status`, `tour_departure_id`, `client_key`)
SELECT 7, @customer_u1, DATE_SUB(NOW(6), INTERVAL 5 DAY), 'CONFIRMED', @dep_board, 'hdv-demo-board-bk-1'
WHERE NOT EXISTS (SELECT 1 FROM `booking` WHERE `client_key` = 'hdv-demo-board-bk-1');

INSERT INTO `booking_reservation` (`booking_id`, `departure_id`, `departure_at`, `seats`, `status`, `expires_at`, `created_at`, `updated_at`)
VALUES (7, @dep_board, DATE_ADD(NOW(6), INTERVAL 45 MINUTE), 2, 'PAID', DATE_ADD(NOW(6), INTERVAL 1 DAY), DATE_SUB(NOW(6), INTERVAL 5 DAY), NOW(6))
ON DUPLICATE KEY UPDATE `status` = 'PAID', `updated_at` = NOW(6);

INSERT INTO `booking_price_snapshot` (`booking_id`, `price_id`, `adult_price`, `child_price`, `toddler_price`, `infant_price`, `single_supplement_price`, `total_amount`, `currency`, `snapshot_at`)
VALUES (7, 1, 8490000.00, 6390000.00, 0.00, 500000.00, 1500000.00, 14880000, 'VND', DATE_SUB(NOW(6), INTERVAL 5 DAY))
ON DUPLICATE KEY UPDATE `total_amount` = VALUES(`total_amount`);

INSERT INTO `booking_pickup_snapshot` (`booking_id`, `departure_id`, `address`, `landmark`, `arrival_time`, `directions_url`, `confirmed_at`, `meeting_point_id`)
VALUES (7, @dep_board, '273 An Dương Vương, Quận 5, TP.HCM', 'Cổng chính ĐH Sài Gòn', '06:00:00', 'https://maps.google.com/?q=10.7599,106.6822', DATE_SUB(NOW(), INTERVAL 4 DAY), '11111111-1111-1111-1111-111111111102')
ON DUPLICATE KEY UPDATE `address` = VALUES(`address`);

INSERT INTO `customer` (`address`, `booking_type`, `birthdate`, `full_name`, `gender`, `status`, `booking_id`)
SELECT 'Quận 5, TP.HCM', 'ADULT', '1992-05-14', 'Phạm Hoàng Nam', 1, 'BOOKED', 7
WHERE NOT EXISTS (SELECT 1 FROM `customer` WHERE `booking_id` = 7 AND `full_name` = 'Phạm Hoàng Nam');
INSERT INTO `customer` (`address`, `booking_type`, `birthdate`, `full_name`, `gender`, `status`, `booking_id`, `guardian_name`, `guardian_phone`)
SELECT 'Quận 5, TP.HCM', 'CHILD', '2016-09-20', 'Phạm Bảo Anh', 0, 'BOOKED', 7, 'Phạm Hoàng Nam', '0901000001'
WHERE NOT EXISTS (SELECT 1 FROM `customer` WHERE `booking_id` = 7 AND `full_name` = 'Phạm Bảo Anh');

INSERT INTO `invoice` (`account_id`, `booking_id`, `day_of_pay`, `pay_method_id`, `status`, `total_booking_tour_expense`)
VALUES (@customer_u1, 7, DATE_SUB(NOW(6), INTERVAL 5 DAY), 1, 'PAID', 14880000)
ON DUPLICATE KEY UPDATE `status` = 'PAID', `total_booking_tour_expense` = VALUES(`total_booking_tour_expense`);

INSERT INTO `payment` (`method`, `account_id`, `booking_id`, `day_of_pay`, `pay_method_id`, `status`, `total_booking_tour_expense`)
SELECT NULL, @customer_u1, 7, DATE_SUB(NOW(6), INTERVAL 5 DAY), 1, 'PAID', 14880000
WHERE NOT EXISTS (SELECT 1 FROM `payment` WHERE `booking_id` = 7);

-- Booking #8 (user2, BOARDING departure 9002, 2 Adults = 16,980,000 VND)
INSERT INTO `booking` (`id`, `account_id`, `created_at`, `status`, `tour_departure_id`, `client_key`)
SELECT 8, @customer_u2, DATE_SUB(NOW(6), INTERVAL 4 DAY), 'CONFIRMED', @dep_board, 'hdv-demo-board-bk-2'
WHERE NOT EXISTS (SELECT 1 FROM `booking` WHERE `client_key` = 'hdv-demo-board-bk-2');

INSERT INTO `booking_reservation` (`booking_id`, `departure_id`, `departure_at`, `seats`, `status`, `expires_at`, `created_at`, `updated_at`)
VALUES (8, @dep_board, DATE_ADD(NOW(6), INTERVAL 45 MINUTE), 2, 'PAID', DATE_ADD(NOW(6), INTERVAL 1 DAY), DATE_SUB(NOW(6), INTERVAL 4 DAY), NOW(6))
ON DUPLICATE KEY UPDATE `status` = 'PAID', `updated_at` = NOW(6);

INSERT INTO `booking_price_snapshot` (`booking_id`, `price_id`, `adult_price`, `child_price`, `toddler_price`, `infant_price`, `single_supplement_price`, `total_amount`, `currency`, `snapshot_at`)
VALUES (8, 1, 8490000.00, 6390000.00, 0.00, 500000.00, 1500000.00, 16980000, 'VND', DATE_SUB(NOW(6), INTERVAL 4 DAY))
ON DUPLICATE KEY UPDATE `total_amount` = VALUES(`total_amount`);

INSERT INTO `booking_pickup_snapshot` (`booking_id`, `departure_id`, `address`, `landmark`, `arrival_time`, `directions_url`, `confirmed_at`, `meeting_point_id`)
VALUES (8, @dep_board, 'Ngã tư Hàng Xanh, Bình Thạnh, TP.HCM', 'Trạm xăng Comeco Hàng Xanh', '06:25:00', 'https://maps.google.com/?q=10.8012,106.7114', DATE_SUB(NOW(), INTERVAL 3 DAY), '11111111-1111-1111-1111-111111111122')
ON DUPLICATE KEY UPDATE `address` = VALUES(`address`);

INSERT INTO `customer` (`address`, `booking_type`, `birthdate`, `full_name`, `gender`, `status`, `booking_id`)
SELECT 'Bình Thạnh, TP.HCM', 'ADULT', '1995-03-11', 'Võ Thị Thu Hà', 0, 'BOOKED', 8
WHERE NOT EXISTS (SELECT 1 FROM `customer` WHERE `booking_id` = 8 AND `full_name` = 'Võ Thị Thu Hà');
INSERT INTO `customer` (`address`, `booking_type`, `birthdate`, `full_name`, `gender`, `status`, `booking_id`)
SELECT 'Bình Thạnh, TP.HCM', 'ADULT', '1994-11-02', 'Đỗ Minh Khoa', 1, 'BOOKED', 8
WHERE NOT EXISTS (SELECT 1 FROM `customer` WHERE `booking_id` = 8 AND `full_name` = 'Đỗ Minh Khoa');

INSERT INTO `invoice` (`account_id`, `booking_id`, `day_of_pay`, `pay_method_id`, `status`, `total_booking_tour_expense`)
VALUES (@customer_u2, 8, DATE_SUB(NOW(6), INTERVAL 4 DAY), 1, 'PAID', 16980000)
ON DUPLICATE KEY UPDATE `status` = 'PAID', `total_booking_tour_expense` = VALUES(`total_booking_tour_expense`);

INSERT INTO `payment` (`method`, `account_id`, `booking_id`, `day_of_pay`, `pay_method_id`, `status`, `total_booking_tour_expense`)
SELECT NULL, @customer_u2, 8, DATE_SUB(NOW(6), INTERVAL 4 DAY), 1, 'PAID', 16980000
WHERE NOT EXISTS (SELECT 1 FROM `payment` WHERE `booking_id` = 8);

SET @c_board_1 = (SELECT `id` FROM `customer` WHERE `booking_id` = 7 AND `full_name` = 'Phạm Hoàng Nam' LIMIT 1);
INSERT INTO `departure_attendance` (`departure_id`, `customer_id`, `status`, `updated_at`, `updated_by`, `note`)
VALUES (@dep_board, @c_board_1, 'BOARDED', NOW(), @hdv_an_id, 'Đã check-in tại điểm đón chính')
ON DUPLICATE KEY UPDATE `status` = 'BOARDED', `updated_at` = NOW();

-- Booking #9 (user1, IN_PROGRESS departure 9003, 2 Adults = 6,580,000 VND)
INSERT INTO `booking` (`id`, `account_id`, `created_at`, `status`, `tour_departure_id`, `client_key`)
SELECT 9, @customer_u1, DATE_SUB(NOW(6), INTERVAL 7 DAY), 'CONFIRMED', @dep_inprog, 'hdv-demo-inprog-bk-1'
WHERE NOT EXISTS (SELECT 1 FROM `booking` WHERE `client_key` = 'hdv-demo-inprog-bk-1');

INSERT INTO `booking_reservation` (`booking_id`, `departure_id`, `departure_at`, `seats`, `status`, `expires_at`, `created_at`, `updated_at`)
VALUES (9, @dep_inprog, DATE_SUB(NOW(6), INTERVAL 2 HOUR), 2, 'PAID', DATE_SUB(NOW(6), INTERVAL 1 DAY), DATE_SUB(NOW(6), INTERVAL 7 DAY), NOW(6))
ON DUPLICATE KEY UPDATE `status` = 'PAID', `updated_at` = NOW(6);

INSERT INTO `booking_price_snapshot` (`booking_id`, `price_id`, `adult_price`, `child_price`, `toddler_price`, `infant_price`, `single_supplement_price`, `total_amount`, `currency`, `snapshot_at`)
VALUES (9, 2, 3290000.00, 2300000.00, 0.00, 300000.00, 800000.00, 6580000, 'VND', DATE_SUB(NOW(6), INTERVAL 7 DAY))
ON DUPLICATE KEY UPDATE `total_amount` = VALUES(`total_amount`);

INSERT INTO `customer` (`address`, `booking_type`, `birthdate`, `full_name`, `gender`, `status`, `booking_id`)
SELECT 'Quận 1, TP.HCM', 'ADULT', '1990-07-08', 'Lý Gia Huy', 1, 'TRAVELING', 9
WHERE NOT EXISTS (SELECT 1 FROM `customer` WHERE `booking_id` = 9 AND `full_name` = 'Lý Gia Huy');
INSERT INTO `customer` (`address`, `booking_type`, `birthdate`, `full_name`, `gender`, `status`, `booking_id`)
SELECT 'Quận 1, TP.HCM', 'ADULT', '1991-08-19', 'Bùi Ngọc Lan', 0, 'TRAVELING', 9
WHERE NOT EXISTS (SELECT 1 FROM `customer` WHERE `booking_id` = 9 AND `full_name` = 'Bùi Ngọc Lan');

INSERT INTO `invoice` (`account_id`, `booking_id`, `day_of_pay`, `pay_method_id`, `status`, `total_booking_tour_expense`)
VALUES (@customer_u1, 9, DATE_SUB(NOW(6), INTERVAL 7 DAY), 1, 'PAID', 6580000)
ON DUPLICATE KEY UPDATE `status` = 'PAID', `total_booking_tour_expense` = VALUES(`total_booking_tour_expense`);

INSERT INTO `payment` (`method`, `account_id`, `booking_id`, `day_of_pay`, `pay_method_id`, `status`, `total_booking_tour_expense`)
SELECT NULL, @customer_u1, 9, DATE_SUB(NOW(6), INTERVAL 7 DAY), 1, 'PAID', 6580000
WHERE NOT EXISTS (SELECT 1 FROM `payment` WHERE `booking_id` = 9);

INSERT INTO `departure_attendance` (`departure_id`, `customer_id`, `status`, `updated_at`, `updated_by`, `note`)
SELECT @dep_inprog, c.`id`, 'BOARDED', DATE_SUB(NOW(), INTERVAL 2 HOUR), @hdv_an_id, 'Lên xe đúng giờ'
FROM `customer` c WHERE c.`booking_id` = 9
ON DUPLICATE KEY UPDATE `status` = 'BOARDED';

-- Booking #10 (user2, AWAITING_CLOSEOUT departure 9004, 2 Adults = 6,580,000 VND)
INSERT INTO `booking` (`id`, `account_id`, `created_at`, `status`, `tour_departure_id`, `client_key`)
SELECT 10, @customer_u2, DATE_SUB(NOW(6), INTERVAL 9 DAY), 'CONFIRMED', @dep_await, 'hdv-demo-await-bk-1'
WHERE NOT EXISTS (SELECT 1 FROM `booking` WHERE `client_key` = 'hdv-demo-await-bk-1');

INSERT INTO `booking_reservation` (`booking_id`, `departure_id`, `departure_at`, `seats`, `status`, `expires_at`, `created_at`, `updated_at`)
VALUES (10, @dep_await, DATE_SUB(NOW(6), INTERVAL 3 DAY), 2, 'PAID', DATE_SUB(NOW(6), INTERVAL 4 DAY), DATE_SUB(NOW(6), INTERVAL 9 DAY), NOW(6))
ON DUPLICATE KEY UPDATE `status` = 'PAID', `updated_at` = NOW(6);

INSERT INTO `booking_price_snapshot` (`booking_id`, `price_id`, `adult_price`, `child_price`, `toddler_price`, `infant_price`, `single_supplement_price`, `total_amount`, `currency`, `snapshot_at`)
VALUES (10, 2, 3290000.00, 2300000.00, 0.00, 300000.00, 800000.00, 6580000, 'VND', DATE_SUB(NOW(6), INTERVAL 9 DAY))
ON DUPLICATE KEY UPDATE `total_amount` = VALUES(`total_amount`);

INSERT INTO `customer` (`address`, `booking_type`, `birthdate`, `full_name`, `gender`, `status`, `booking_id`)
SELECT 'Quận 3, TP.HCM', 'ADULT', '1988-02-12', 'Huỳnh Tấn Phát', 1, 'COMPLETE', 10
WHERE NOT EXISTS (SELECT 1 FROM `customer` WHERE `booking_id` = 10 AND `full_name` = 'Huỳnh Tấn Phát');
INSERT INTO `customer` (`address`, `booking_type`, `birthdate`, `full_name`, `gender`, `status`, `booking_id`)
SELECT 'Quận 3, TP.HCM', 'ADULT', '1989-04-25', 'Ngô Thanh Thảo', 0, 'COMPLETE', 10
WHERE NOT EXISTS (SELECT 1 FROM `customer` WHERE `booking_id` = 10 AND `full_name` = 'Ngô Thanh Thảo');

INSERT INTO `invoice` (`account_id`, `booking_id`, `day_of_pay`, `pay_method_id`, `status`, `total_booking_tour_expense`)
VALUES (@customer_u2, 10, DATE_SUB(NOW(6), INTERVAL 9 DAY), 1, 'PAID', 6580000)
ON DUPLICATE KEY UPDATE `status` = 'PAID', `total_booking_tour_expense` = VALUES(`total_booking_tour_expense`);

INSERT INTO `payment` (`method`, `account_id`, `booking_id`, `day_of_pay`, `pay_method_id`, `status`, `total_booking_tour_expense`)
SELECT NULL, @customer_u2, 10, DATE_SUB(NOW(6), INTERVAL 9 DAY), 1, 'PAID', 6580000
WHERE NOT EXISTS (SELECT 1 FROM `payment` WHERE `booking_id` = 10);

INSERT INTO `departure_attendance` (`departure_id`, `customer_id`, `status`, `updated_at`, `updated_by`, `note`)
SELECT @dep_await, c.`id`, 'RETURNED', DATE_SUB(NOW(), INTERVAL 8 HOUR), @hdv_binh_id, 'Đã trả khách đủ'
FROM `customer` c WHERE c.`booking_id` = 10
ON DUPLICATE KEY UPDATE `status` = 'RETURNED';

INSERT INTO `departure_trip_report` (`departure_id`, `guide_id`, `status`, `summary`, `incident_note`, `handover_note`, `submitted_at`, `reviewed_by`, `reviewed_at`, `admin_comment`)
VALUES (@dep_await, @hdv_binh_id, 'SUBMITTED', 'Đoàn hoàn thành 100% lịch trình, khách hài lòng về khách sạn và bữa ăn.', 'Mưa nhẹ buổi chiều ngày 2, đã linh hoạt điều chỉnh giờ tham quan.', 'Đã bàn giao toàn bộ hóa đơn chi phí đoàn cho điều hành.', DATE_SUB(NOW(), INTERVAL 2 HOUR), NULL, NULL, NULL)
ON DUPLICATE KEY UPDATE `status` = 'SUBMITTED', `submitted_at` = VALUES(`submitted_at`);

-- Booking #11 (user1, COMPLETED departure 9005, 3 Adults = 25,470,000 VND)
INSERT INTO `booking` (`id`, `account_id`, `created_at`, `status`, `tour_departure_id`, `client_key`)
SELECT 11, @customer_u1, DATE_SUB(NOW(6), INTERVAL 20 DAY), 'CONFIRMED', @dep_comp, 'hdv-demo-comp-bk-1'
WHERE NOT EXISTS (SELECT 1 FROM `booking` WHERE `client_key` = 'hdv-demo-comp-bk-1');

INSERT INTO `booking_reservation` (`booking_id`, `departure_id`, `departure_at`, `seats`, `status`, `expires_at`, `created_at`, `updated_at`)
VALUES (11, @dep_comp, DATE_SUB(NOW(6), INTERVAL 10 DAY), 3, 'PAID', DATE_SUB(NOW(6), INTERVAL 15 DAY), DATE_SUB(NOW(6), INTERVAL 20 DAY), NOW(6))
ON DUPLICATE KEY UPDATE `status` = 'PAID', `updated_at` = NOW(6);

INSERT INTO `booking_price_snapshot` (`booking_id`, `price_id`, `adult_price`, `child_price`, `toddler_price`, `infant_price`, `single_supplement_price`, `total_amount`, `currency`, `snapshot_at`)
VALUES (11, 1, 8490000.00, 6390000.00, 0.00, 500000.00, 1500000.00, 25470000, 'VND', DATE_SUB(NOW(6), INTERVAL 20 DAY))
ON DUPLICATE KEY UPDATE `total_amount` = VALUES(`total_amount`);

INSERT INTO `customer` (`address`, `booking_type`, `birthdate`, `full_name`, `gender`, `status`, `booking_id`)
SELECT 'Quận 7, TP.HCM', 'ADULT', '1986-01-15', 'Đặng Văn Cường', 1, 'COMPLETE', 11
WHERE NOT EXISTS (SELECT 1 FROM `customer` WHERE `booking_id` = 11 AND `full_name` = 'Đặng Văn Cường');
INSERT INTO `customer` (`address`, `booking_type`, `birthdate`, `full_name`, `gender`, `status`, `booking_id`)
SELECT 'Quận 7, TP.HCM', 'ADULT', '1987-06-30', 'Trương Mỹ Linh', 0, 'COMPLETE', 11
WHERE NOT EXISTS (SELECT 1 FROM `customer` WHERE `booking_id` = 11 AND `full_name` = 'Trương Mỹ Linh');
INSERT INTO `customer` (`address`, `booking_type`, `birthdate`, `full_name`, `gender`, `status`, `booking_id`)
SELECT 'Quận 7, TP.HCM', 'ADULT', '1993-10-10', 'Hoàng Đức Thịnh', 1, 'BOOKED', 11
WHERE NOT EXISTS (SELECT 1 FROM `customer` WHERE `booking_id` = 11 AND `full_name` = 'Hoàng Đức Thịnh');

INSERT INTO `invoice` (`account_id`, `booking_id`, `day_of_pay`, `pay_method_id`, `status`, `total_booking_tour_expense`)
VALUES (@customer_u1, 11, DATE_SUB(NOW(6), INTERVAL 20 DAY), 1, 'PAID', 25470000)
ON DUPLICATE KEY UPDATE `status` = 'PAID', `total_booking_tour_expense` = VALUES(`total_booking_tour_expense`);

INSERT INTO `payment` (`method`, `account_id`, `booking_id`, `day_of_pay`, `pay_method_id`, `status`, `total_booking_tour_expense`)
SELECT NULL, @customer_u1, 11, DATE_SUB(NOW(6), INTERVAL 20 DAY), 1, 'PAID', 25470000
WHERE NOT EXISTS (SELECT 1 FROM `payment` WHERE `booking_id` = 11);

SET @c_comp_1 = (SELECT `id` FROM `customer` WHERE `booking_id` = 11 AND `full_name` = 'Đặng Văn Cường' LIMIT 1);
SET @c_comp_2 = (SELECT `id` FROM `customer` WHERE `booking_id` = 11 AND `full_name` = 'Trương Mỹ Linh' LIMIT 1);
SET @c_comp_3 = (SELECT `id` FROM `customer` WHERE `booking_id` = 11 AND `full_name` = 'Hoàng Đức Thịnh' LIMIT 1);

INSERT INTO `departure_attendance` (`departure_id`, `customer_id`, `status`, `updated_at`, `updated_by`, `note`)
VALUES
  (@dep_comp, @c_comp_1, 'RETURNED',  DATE_SUB(NOW(), INTERVAL 8 DAY),  @hdv_an_id, 'Hoàn thành chuyến đi'),
  (@dep_comp, @c_comp_2, 'SEPARATED', DATE_SUB(NOW(), INTERVAL 8 DAY),  @hdv_an_id, 'Khách xin tách đoàn sớm tại điểm cuối, đã ký xác nhận'),
  (@dep_comp, @c_comp_3, 'NO_SHOW',   DATE_SUB(NOW(), INTERVAL 10 DAY), @hdv_an_id, 'Khách không có mặt tại điểm đón')
ON DUPLICATE KEY UPDATE `status` = VALUES(`status`), `note` = VALUES(`note`);

INSERT INTO `departure_trip_report` (`departure_id`, `guide_id`, `status`, `summary`, `incident_note`, `handover_note`, `submitted_at`, `reviewed_by`, `reviewed_at`, `admin_comment`)
VALUES (@dep_comp, @hdv_an_id, 'APPROVED', 'Chuyến đi kết thúc đúng kế hoạch. 1 khách vắng mặt lúc khởi hành, 1 khách tách đoàn có xác nhận.', NULL, 'Đã hoàn tất bàn giao chứng từ.', DATE_SUB(NOW(), INTERVAL 8 DAY), @admin_id, DATE_SUB(NOW(), INTERVAL 8 DAY), 'Đã duyệt báo cáo và chốt chuyến.')
ON DUPLICATE KEY UPDATE `status` = 'APPROVED';

-- Operation event for DECLINED departure
INSERT INTO `departure_operation_event` (`departure_id`, `actor_id`, `action`, `note`, `created_at`)
SELECT @dep_decl, @hdv_binh_id, 'GUIDE_DECLINED', 'Trùng lịch công việc gia đình đột xuất', DATE_SUB(NOW(), INTERVAL 1 HOUR)
WHERE NOT EXISTS (
  SELECT 1 FROM `departure_operation_event`
  WHERE `departure_id` = @dep_decl AND `action` = 'GUIDE_DECLINED'
);

SET FOREIGN_KEY_CHECKS = @sgu_previous_fk;
