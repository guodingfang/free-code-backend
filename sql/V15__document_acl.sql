-- Document-level ACL: user/role + view/edit
-- 注释已在此写全：已有数据卷由 V24__fix_table_comments.sql 补齐（本文件用 IF NOT EXISTS，
-- 对已存在的表不会生效）。
CREATE TABLE IF NOT EXISTS `rq_document_acl` (
  `id` BIGINT NOT NULL COMMENT '主键（雪花 ID）',
  `document_id` BIGINT NOT NULL COMMENT '文档 ID（rq_document.id）',
  `subject_type` VARCHAR(16) NOT NULL COMMENT '授权主体类型：user / role',
  `subject_id` BIGINT NOT NULL COMMENT '授权主体 ID（用户 ID 或角色 ID）',
  `permission` VARCHAR(16) NOT NULL COMMENT '权限：view / edit',
  `created_by` VARCHAR(64) DEFAULT NULL COMMENT '创建人',
  `created_at` DATETIME DEFAULT NULL COMMENT '创建时间',
  `updated_at` DATETIME DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_document_acl_subject` (`document_id`, `subject_type`, `subject_id`, `permission`),
  KEY `idx_document_acl_document` (`document_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  COMMENT='文档访问控制（ACL）：按用户/角色授予 view / edit';
