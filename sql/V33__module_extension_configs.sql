-- =====================================================
-- V33: 模块级扩展能力默认配置（extensionConfigs，2026-12-23）
--
-- pg_module.extension_configs JSON 对象：按能力 id 索引的模块级默认配置，
-- 例如 {"date-switch":{"segments":[...]}}。后端只原样存取，不解析内部结构。
-- 存量模块为 NULL 时读取按 {} 处理，无需回填。
--
-- 幂等：表 / 列存在性守卫。注意 SQL 迁移按文件名字典序执行，V33 早于 V1__init_page，
-- 全新数据卷上 pg_module 还不存在，此时跳过（V1 建表 DDL 已直接包含该列）。
-- =====================================================

SET NAMES utf8mb4;

CREATE DATABASE IF NOT EXISTS `free_page` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE `free_page`;

DROP PROCEDURE IF EXISTS `add_pg_module_extension_configs`;
DELIMITER $$
CREATE PROCEDURE `add_pg_module_extension_configs`()
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.TABLES
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pg_module'
    ) AND NOT EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pg_module' AND COLUMN_NAME = 'extension_configs'
    ) THEN
        ALTER TABLE `pg_module`
            ADD COLUMN `extension_configs` JSON DEFAULT NULL
                COMMENT '模块级扩展能力默认配置（JSON 对象；按能力 id 索引，空/缺省表示未配置）'
                AFTER `extensions`;
    END IF;
END$$
DELIMITER ;

CALL `add_pg_module_extension_configs`();
DROP PROCEDURE IF EXISTS `add_pg_module_extension_configs`;
