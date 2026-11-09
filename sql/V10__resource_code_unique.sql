-- =====================================================
-- V10: 资源 code 唯一性（P0 前置）
--
-- 背景：pg_data_source.code / pg_variable.code / pg_dict.dict_type 是 PageSchema
-- 绑定时使用的业务键，此前没有唯一约束，重复 code 会导致绑定歧义。
-- 与 pg_component 的 uk_code_active 保持一致：用函数索引，只约束未删除行，
-- 软删除后同名 code 可以重新创建。
--
-- 幂等：MySQL 不支持 CREATE INDEX IF NOT EXISTS，这里查 information_schema.STATISTICS
-- 后再执行；重复执行不会报错。
--
-- ⚠️ 初始化脚本按文件名字典序执行，V10 会排在 V1__init_page.sql 之前。
--    因此：1) 先判断目标表是否存在，不存在则整段跳过；
--          2) 全新数据卷由 V1__init_page.sql 的建表语句直接包含这三个索引。
--    已有数据卷手工执行：
--      docker exec -i free-mysql mysql -uroot -proot < sql/V10__resource_code_unique.sql
--
-- 注意：若存量数据已有重复 code，加索引会失败（Duplicate entry）。先看每节顶部的
-- 重复检测输出，清理后再重跑本脚本。
-- =====================================================

SET NAMES utf8mb4;

-- -----------------------------------------------------
-- 0. 重复检测（只读，先确认结果为空）
--    有结果时按 id 较小的保留，其余手工改名或软删。
--    表不存在（全新数据卷，V1 尚未执行）时跳过。
-- -----------------------------------------------------
SET @has_pg_data_source = (
    SELECT COUNT(*) FROM information_schema.TABLES
    WHERE TABLE_SCHEMA = 'free_page' AND TABLE_NAME = 'pg_data_source'
);
SET @sql = IF(@has_pg_data_source > 0,
    'SELECT ''pg_data_source.code'' AS resource, `code`, COUNT(*) AS dup_count,
            GROUP_CONCAT(`id` ORDER BY `id`) AS ids
     FROM `free_page`.`pg_data_source`
     WHERE `deleted` = 0 AND `code` IS NOT NULL AND `code` <> ''''
     GROUP BY `code` HAVING COUNT(*) > 1',
    'DO 0');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_pg_variable = (
    SELECT COUNT(*) FROM information_schema.TABLES
    WHERE TABLE_SCHEMA = 'free_page' AND TABLE_NAME = 'pg_variable'
);
SET @sql = IF(@has_pg_variable > 0,
    'SELECT ''pg_variable.code'' AS resource, `code`, COUNT(*) AS dup_count,
            GROUP_CONCAT(`id` ORDER BY `id`) AS ids
     FROM `free_page`.`pg_variable`
     WHERE `deleted` = 0 AND `code` IS NOT NULL AND `code` <> ''''
     GROUP BY `code` HAVING COUNT(*) > 1',
    'DO 0');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_pg_dict = (
    SELECT COUNT(*) FROM information_schema.TABLES
    WHERE TABLE_SCHEMA = 'free_page' AND TABLE_NAME = 'pg_dict'
);
SET @sql = IF(@has_pg_dict > 0,
    'SELECT ''pg_dict.dict_type'' AS resource, `dict_type`, COUNT(*) AS dup_count,
            GROUP_CONCAT(`id` ORDER BY `id`) AS ids
     FROM `free_page`.`pg_dict`
     WHERE `deleted` = 0 AND `dict_type` IS NOT NULL AND `dict_type` <> ''''
     GROUP BY `dict_type` HAVING COUNT(*) > 1',
    'DO 0');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- 1. free_page.pg_data_source.code
-- -----------------------------------------------------
SET @idx_exists = (
    SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = 'free_page'
      AND TABLE_NAME = 'pg_data_source'
      AND INDEX_NAME = 'uk_code_active'
);
SET @ddl = IF(@has_pg_data_source > 0 AND @idx_exists = 0,
    'ALTER TABLE `free_page`.`pg_data_source` ADD UNIQUE KEY `uk_code_active` ((IF(`deleted` = 0, `code`, NULL)))',
    'DO 0');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- 2. free_page.pg_variable.code
-- -----------------------------------------------------
SET @idx_exists = (
    SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = 'free_page'
      AND TABLE_NAME = 'pg_variable'
      AND INDEX_NAME = 'uk_code_active'
);
SET @ddl = IF(@has_pg_variable > 0 AND @idx_exists = 0,
    'ALTER TABLE `free_page`.`pg_variable` ADD UNIQUE KEY `uk_code_active` ((IF(`deleted` = 0, `code`, NULL)))',
    'DO 0');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- 3. free_page.pg_dict.dict_type
-- -----------------------------------------------------
SET @idx_exists = (
    SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = 'free_page'
      AND TABLE_NAME = 'pg_dict'
      AND INDEX_NAME = 'uk_dict_type_active'
);
SET @ddl = IF(@has_pg_dict > 0 AND @idx_exists = 0,
    'ALTER TABLE `free_page`.`pg_dict` ADD UNIQUE KEY `uk_dict_type_active` ((IF(`deleted` = 0, `dict_type`, NULL)))',
    'DO 0');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_pg_data_source = NULL;
SET @has_pg_variable = NULL;
SET @has_pg_dict = NULL;
SET @idx_exists = NULL;
SET @sql = NULL;
SET @ddl = NULL;
