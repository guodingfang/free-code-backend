-- =====================================================
-- V4: 页面版本的环境部署指针（幂等）
--
-- 背景：发布版本快照本身与"部署到哪个环境"解耦。
--   pg_page_version    —— 页面每一版的不可变快照（版本线）
--   pg_page_env        —— 某个页面在某个环境当前指向哪个版本（部署指针）
-- 同一份快照可同时被 test / pre / prod 指向；切换环境版本只改指针，不产生新版本。
--
-- 本脚本为已存在的库补表，并把当前已发布页面回填为 prod 指针，
-- 使旧数据在升级后继续可按 prod 读取。
-- =====================================================

-- docker-entrypoint-initdb.d 逐个执行脚本时不带默认库，必须显式指定
-- 容器内 mysql 客户端默认 character_set_client=latin1，不加这行中文注释会被双重编码成乱码
SET NAMES utf8mb4;

USE `free_page`;

CREATE TABLE IF NOT EXISTS `pg_page_env` (
    `id` BIGINT NOT NULL,
    `page_id` BIGINT NOT NULL,
    `env` VARCHAR(20) NOT NULL COMMENT '环境：test / pre / prod',
    `version` VARCHAR(20) NOT NULL COMMENT '当前指向的版本号（语义化 1.0.x）',
    `schema_ref` VARCHAR(100) DEFAULT NULL COMMENT 'MongoDB 快照 _id（冗余自 pg_page_version）',
    `operator` VARCHAR(50) DEFAULT NULL,
    `deployed_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_page_env` (`page_id`, `env`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='页面环境部署指针（page + env → version）';

-- 回填：当前已发布页面的 pg_page.version 视为 prod 部署
-- id 用 UUID_SHORT()（约 1.7e13 量级，与雪花 ID 不在同一数量级，不会冲突）；已有 prod 指针则跳过
INSERT INTO `pg_page_env` (`id`, `page_id`, `env`, `version`, `schema_ref`, `operator`, `deployed_at`, `created_at`, `updated_at`)
SELECT UUID_SHORT(), v.`page_id`, 'prod', v.`version`, v.`schema_ref`, v.`operator`,
       v.`created_at`, NOW(), NOW()
FROM `pg_page_version` v
JOIN `pg_page` p ON p.`id` = v.`page_id` AND p.`deleted` = 0
WHERE p.`status` = 'published'
  AND p.`version` = v.`version`
  AND NOT EXISTS (
      SELECT 1 FROM `pg_page_env` e
      WHERE e.`page_id` = v.`page_id` AND e.`env` = 'prod'
  );
