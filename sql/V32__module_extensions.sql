-- =====================================================
-- V32: 模块扩展能力（extensions，2026-12-23）
--
-- pg_module.extensions JSON 数组：模块启用的可选扩展能力 id，如 ["date-switch"]。
-- 不建能力表、不校验能力是否已安装；存量模块为 NULL 时读取按 [] 处理，无需回填。
--
-- 幂等：表 / 列存在性守卫。注意 SQL 迁移按文件名字典序执行，V32 早于 V1__init_page，
-- 全新数据卷上 pg_module 还不存在，此时跳过（V1 建表 DDL 已直接包含该列）。
-- =====================================================

SET NAMES utf8mb4;

CREATE DATABASE IF NOT EXISTS `free_page` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE `free_page`;

DROP PROCEDURE IF EXISTS `add_pg_module_extensions`;
DELIMITER $$
CREATE PROCEDURE `add_pg_module_extensions`()
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.TABLES
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pg_module'
    ) AND NOT EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pg_module' AND COLUMN_NAME = 'extensions'
    ) THEN
        ALTER TABLE `pg_module`
            ADD COLUMN `extensions` JSON DEFAULT NULL
                COMMENT '已启用的可选扩展能力 id 数组（JSON；空/缺省表示未启用）'
                AFTER `interceptors`;
    END IF;
END$$
DELIMITER ;

CALL `add_pg_module_extensions`();
DROP PROCEDURE IF EXISTS `add_pg_module_extensions`;
