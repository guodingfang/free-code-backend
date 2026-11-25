-- Page-level ACL: user/role + view/edit/publish/delete
-- Run manually on existing volumes; included for fresh volumes.
-- 注释已在此写全：已有数据卷由 V24__fix_table_comments.sql 补齐（本文件用 IF NOT EXISTS，
-- 对已存在的表不会生效，所以历史数据卷必须靠 V24）。
--
-- ⚠️ 必须自带库上下文：本文件字典序排在 V1__init_page.sql 之前，
--    docker-entrypoint 执行时没有默认库（早期版本因此报 ERROR 1046 No database selected，
--    只是被更早的 V13__metric_link_auto 失败挡住才没暴露）。带上 CREATE DATABASE IF NOT EXISTS
--    后本文件与执行顺序无关。
-- 容器内 mysql 客户端默认 character_set_client=latin1，不加这行中文注释会被双重编码成乱码
SET NAMES utf8mb4;

CREATE DATABASE IF NOT EXISTS `free_page`
    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE `free_page`;

CREATE TABLE IF NOT EXISTS `pg_page_acl` (
  `id` BIGINT NOT NULL COMMENT '主键（雪花 ID）',
  `page_id` BIGINT NOT NULL COMMENT '页面 ID（pg_page.id）',
  `subject_type` VARCHAR(16) NOT NULL COMMENT '授权主体类型：user / role',
  `subject_id` BIGINT NOT NULL COMMENT '授权主体 ID（用户 ID 或角色 ID）',
  `permission` VARCHAR(16) NOT NULL COMMENT '权限：view / edit / publish / delete',
  `created_by` VARCHAR(64) DEFAULT NULL COMMENT '创建人',
  `created_at` DATETIME DEFAULT NULL COMMENT '创建时间',
  `updated_at` DATETIME DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_page_acl_subject` (`page_id`, `subject_type`, `subject_id`, `permission`),
  KEY `idx_page_acl_page` (`page_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  COMMENT='页面访问控制（ACL）：按用户/角色授予 view / edit / publish / delete';
