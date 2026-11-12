-- Page-level ACL: user/role + view/edit/publish/delete
-- Run manually on existing volumes; included for fresh volumes.
CREATE TABLE IF NOT EXISTS `pg_page_acl` (
  `id` BIGINT NOT NULL,
  `page_id` BIGINT NOT NULL,
  `subject_type` VARCHAR(16) NOT NULL,
  `subject_id` BIGINT NOT NULL,
  `permission` VARCHAR(16) NOT NULL,
  `created_by` VARCHAR(64) DEFAULT NULL,
  `created_at` DATETIME DEFAULT NULL,
  `updated_at` DATETIME DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_page_acl_subject` (`page_id`, `subject_type`, `subject_id`, `permission`),
  KEY `idx_page_acl_page` (`page_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
