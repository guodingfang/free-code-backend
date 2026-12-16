-- =====================================================
-- V28: 物料空间 + 标签（幂等）
--
-- pg_material_space：物料的一级容器（项目 / 团队 / 公共素材），
--   默认空间由 free-page 启动时自动创建并回填历史物料（space_id=0）。
-- pg_material.space_id：所属空间（pg_material_space.id）。
-- pg_material.tags：JSON 字符串数组，例如 ["新能源","深色","logo"]；
--   多标签筛选走 MySQL JSON_CONTAINS，保持单表即可。
--
-- 注意：全新数据卷上 V1__init_page.sql 先于本脚本执行，已包含最终结构；
-- 本脚本在已有数据卷上补齐列与表，可重复执行。
-- =====================================================

CREATE DATABASE IF NOT EXISTS `free_page` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE `free_page`;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS `pg_material_space` (
    `id` BIGINT NOT NULL COMMENT '主键（雪花 ID，应用侧生成）',
    `code` VARCHAR(50) NOT NULL COMMENT '空间编码（软删唯一），缺省自动生成',
    `name` VARCHAR(100) NOT NULL COMMENT '空间名称',
    `description` VARCHAR(255) DEFAULT NULL COMMENT '空间说明',
    `owner_id` BIGINT DEFAULT NULL COMMENT '空间所有者用户 id（默认空间为 0/system）',
    `owner_name` VARCHAR(50) DEFAULT NULL COMMENT '所有者用户名快照',
    `is_default` TINYINT NOT NULL DEFAULT 0 COMMENT '是否默认空间：1 是 / 0 否（不可删除）',
    `sort` INT NOT NULL DEFAULT 0 COMMENT '排序（升序）',
    `deleted` TINYINT NOT NULL DEFAULT 0 COMMENT '软删除：0 正常 / 1 已删',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_material_space_code_active` ((IF(`deleted` = 0, `code`, NULL)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='物料空间（一级容器）';

DROP PROCEDURE IF EXISTS `add_material_space_tag`;
DELIMITER $$
CREATE PROCEDURE `add_material_space_tag`()
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.TABLES
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pg_material'
    ) THEN
        IF NOT EXISTS (
            SELECT 1 FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pg_material' AND COLUMN_NAME = 'space_id'
        ) THEN
            ALTER TABLE `pg_material`
                ADD COLUMN `space_id` BIGINT NOT NULL DEFAULT 0
                    COMMENT '所属空间 ID（pg_material_space.id；0 表示待回填到默认空间）' AFTER `uploader_name`,
                ADD KEY `idx_material_space` (`space_id`);
        END IF;

        IF NOT EXISTS (
            SELECT 1 FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pg_material' AND COLUMN_NAME = 'tags'
        ) THEN
            ALTER TABLE `pg_material`
                ADD COLUMN `tags` JSON DEFAULT NULL
                    COMMENT '标签数组（JSON）：["新能源","深色"]，最多 10 个' AFTER `space_id`;
        END IF;
    END IF;
END$$
DELIMITER ;

CALL `add_material_space_tag`();
DROP PROCEDURE IF EXISTS `add_material_space_tag`;
