-- Apply before deploying the schedule audit feature. Safe to run repeatedly.
CREATE TABLE IF NOT EXISTS `schedule_audit_result` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `audit_day` DATE NOT NULL,
  `checked_at` DATETIME(6) NOT NULL,
  `trigger_source` VARCHAR(10) NOT NULL,
  `checked_count` INT NOT NULL,
  `normal_count` INT NOT NULL,
  `ai_status` VARCHAR(30) NOT NULL,
  `ai_reason` VARCHAR(500) NULL,
  `findings_json` LONGTEXT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_schedule_audit_checked_at` (`checked_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

ALTER TABLE `schedule_audit_result`
  MODIFY COLUMN `findings_json` LONGTEXT NULL;
