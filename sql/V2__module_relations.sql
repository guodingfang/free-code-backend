-- =====================================================
-- V2: 模块资源关系 1:N -> N:M（幂等）
-- 兼容两种数据库：
--   1) 由新 V1 初始化的库：module_id 已不存在 -> 只建表，不复制/不删列
--   2) 旧库：module_id 存在 -> 复制有效关联，再删除列
-- 可重复执行。
-- =====================================================

USE `free_page`;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS `pg_module_variable` (
    `module_id` BIGINT NOT NULL,
    `variable_id` BIGINT NOT NULL,
    PRIMARY KEY (`module_id`, `variable_id`),
    KEY `idx_pg_module_variable_variable` (`variable_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模块-变量关联表';

CREATE TABLE IF NOT EXISTS `pg_module_data_source` (
    `module_id` BIGINT NOT NULL,
    `data_source_id` BIGINT NOT NULL,
    PRIMARY KEY (`module_id`, `data_source_id`),
    KEY `idx_pg_module_data_source_data_source` (`data_source_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模块-数据源关联表';

CREATE TABLE IF NOT EXISTS `pg_module_dict` (
    `module_id` BIGINT NOT NULL,
    `dict_id` BIGINT NOT NULL,
    PRIMARY KEY (`module_id`, `dict_id`),
    KEY `idx_pg_module_dict_dict` (`dict_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模块-字典关联表';

DROP PROCEDURE IF EXISTS `migrate_module_relations`;
DELIMITER $$
CREATE PROCEDURE `migrate_module_relations`()
BEGIN
    -- ---------- pg_variable ----------
    IF EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE()
          AND TABLE_NAME = 'pg_variable'
          AND COLUMN_NAME = 'module_id'
    ) THEN
        SET @sql = 'INSERT IGNORE INTO `pg_module_variable` (`module_id`, `variable_id`)
                    SELECT v.`module_id`, v.`id`
                    FROM `pg_variable` v
                    JOIN `pg_module` m ON m.`id` = v.`module_id` AND m.`deleted` = 0
                    WHERE v.`module_id` IS NOT NULL AND v.`deleted` = 0';
        PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

        SET @sql = 'ALTER TABLE `pg_variable` DROP COLUMN `module_id`';
        PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
    END IF;

    -- ---------- pg_data_source ----------
    IF EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE()
          AND TABLE_NAME = 'pg_data_source'
          AND COLUMN_NAME = 'module_id'
    ) THEN
        SET @sql = 'INSERT IGNORE INTO `pg_module_data_source` (`module_id`, `data_source_id`)
                    SELECT d.`module_id`, d.`id`
                    FROM `pg_data_source` d
                    JOIN `pg_module` m ON m.`id` = d.`module_id` AND m.`deleted` = 0
                    WHERE d.`module_id` IS NOT NULL AND d.`deleted` = 0';
        PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

        SET @sql = 'ALTER TABLE `pg_data_source` DROP COLUMN `module_id`';
        PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
    END IF;

    -- ---------- pg_dict ----------
    IF EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE()
          AND TABLE_NAME = 'pg_dict'
          AND COLUMN_NAME = 'module_id'
    ) THEN
        SET @sql = 'INSERT IGNORE INTO `pg_module_dict` (`module_id`, `dict_id`)
                    SELECT d.`module_id`, d.`id`
                    FROM `pg_dict` d
                    JOIN `pg_module` m ON m.`id` = d.`module_id` AND m.`deleted` = 0
                    WHERE d.`module_id` IS NOT NULL AND d.`deleted` = 0';
        PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

        SET @sql = 'ALTER TABLE `pg_dict` DROP COLUMN `module_id`';
        PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
    END IF;
END$$
DELIMITER ;

CALL `migrate_module_relations`();
DROP PROCEDURE IF EXISTS `migrate_module_relations`;
