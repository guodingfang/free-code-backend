-- Document-level ACL: user/role + view/edit
CREATE TABLE IF NOT EXISTS `rq_document_acl` (
  `id` BIGINT NOT NULL,
  `document_id` BIGINT NOT NULL,
  `subject_type` VARCHAR(16) NOT NULL,
  `subject_id` BIGINT NOT NULL,
  `permission` VARCHAR(16) NOT NULL,
  `created_by` VARCHAR(64) DEFAULT NULL,
  `created_at` DATETIME DEFAULT NULL,
  `updated_at` DATETIME DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_document_acl_subject` (`document_id`, `subject_type`, `subject_id`, `permission`),
  KEY `idx_document_acl_document` (`document_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
