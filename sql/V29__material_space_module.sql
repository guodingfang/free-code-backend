-- =====================================================
-- V29: 物料空间绑定模块（幂等）
--
-- pg_material_space.module_id：空间归属的模块（pg_module.id）。
--   NULL 表示共享（默认空间）；按模块取物料时取「module_id = 当前模块」+「默认空间」。
--   物料空间页面/接口可通过 materialSpace.create/update 的 moduleId 维护；
--   默认空间不可绑定模块。
--
-- 全新数据卷上 V1__init_page.sql 已包含该列；本脚本在已有数据卷上补齐。
-- =====================================================

CREATE DATABASE IF NOT EXISTS `free_page` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE `free_page`;
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS `add_material_space_module`;
DELIMITER $$
CREATE PROCEDURE `add_material_space_module`()
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pg_material_space' AND COLUMN_NAME = 'module_id'
    ) THEN
        ALTER TABLE `pg_material_space`
            ADD COLUMN `module_id` BIGINT DEFAULT NULL
                COMMENT '绑定的模块 ID（NULL=共享；默认空间恒为 NULL）' AFTER `sort`,
            ADD KEY `idx_material_space_module` (`module_id`);
    END IF;
END$$
DELIMITER ;

CALL `add_material_space_module`();
DROP PROCEDURE IF EXISTS `add_material_space_module`;
