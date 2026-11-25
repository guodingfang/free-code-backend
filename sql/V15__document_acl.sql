-- Document-level ACL: user/role + view/edit
-- 注释已在此写全：已有数据卷由 V24__fix_table_comments.sql 补齐（本文件用 IF NOT EXISTS，
-- 对已存在的表不会生效）。
--
-- ⚠️ 必须自带库上下文：本文件字典序排在 V8__init_knowledge.sql 之前，
--    docker-entrypoint 执行时没有默认库（早期版本报 ERROR 1046 No database selected）。
-- 容器内 mysql 客户端默认 character_set_client=latin1，不加这行中文注释会被双重编码成乱码
SET NAMES utf8mb4;

CREATE DATABASE IF NOT EXISTS `free_knowledge`
    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE `free_knowledge`;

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
