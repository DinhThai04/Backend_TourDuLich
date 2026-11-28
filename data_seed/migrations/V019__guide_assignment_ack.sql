-- V019: Guide assignment acknowledgement/decline workflow (HDV Phase 2.2)
-- Extends sgu_order.departure_guide_assignment while preserving PK (departure_id).

ALTER TABLE `departure_guide_assignment`
  ADD COLUMN IF NOT EXISTS `status` VARCHAR(20) NOT NULL DEFAULT 'ASSIGNED',
  ADD COLUMN IF NOT EXISTS `responded_at` DATETIME DEFAULT NULL,
  ADD COLUMN IF NOT EXISTS `decline_reason` VARCHAR(500) DEFAULT NULL;
