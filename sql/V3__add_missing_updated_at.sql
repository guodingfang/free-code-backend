-- =====================================================
-- V3: 补齐缺失的 updated_at 列（幂等）
--
-- 背景：free-page / free-system 的 MySQL 实体统一继承 BaseEntity，
-- 而 MybatisPlusConfig 的 MetaObjectHandler 在 insert 时会填充 updatedAt，
-- 导致 INSERT 语句总是带上 updated_at。以下表原先没有该列，写操作会报
--   ERROR 1054 (42S22): Unknown column 'updated_at' in 'field list'
--   pg_page_version —— 页面发布(/api/pages/publish)与版本列表失败
--   sys_log         —— @AuditLog 审计落库失败（注解已接线，缺列会直接丢日志）
-- V1 已为新建库补上该列；本脚本负责升级已存在的库。
-- =====================================================

USE `free_page`;
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS `add_missing_updated_at`;
DELIMITER $$
CREATE PROCEDURE `add_missing_updated_at`()
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE()
          AND TABLE_NAME = 'pg_page_version'
          AND COLUMN_NAME = 'updated_at'
    ) THEN
        ALTER TABLE `pg_page_version`
            ADD COLUMN `updated_at` DATETIME NOT NULL
                DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
                AFTER `created_at`;
    END IF;
END$$
DELIMITER ;
CALL `add_missing_updated_at`();
DROP PROCEDURE IF EXISTS `add_missing_updated_at`;

USE `free_system`;
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS `add_missing_updated_at`;
DELIMITER $$
CREATE PROCEDURE `add_missing_updated_at`()
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE()
          AND TABLE_NAME = 'sys_log'
          AND COLUMN_NAME = 'updated_at'
    ) THEN
        ALTER TABLE `sys_log`
            ADD COLUMN `updated_at` DATETIME NOT NULL
                DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
                AFTER `created_at`;
    END IF;
END$$
DELIMITER ;
CALL `add_missing_updated_at`();
DROP PROCEDURE IF EXISTS `add_missing_updated_at`;
