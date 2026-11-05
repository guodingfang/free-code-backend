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
-- 注意：
-- 1) 若存量数据已有重复 code，加索引会失败（Duplicate entry）。先执行每节顶部的
--    重复检测 SQL，清理后再重跑本脚本。
-- 2) sql/ 目录只在 MySQL 数据卷为空时由 initdb 执行；已有库需手工执行：
--    docker exec -i free-mysql mysql -uroot -proot < sql/V10__resource_code_unique.sql
-- =====================================================

SET NAMES utf8mb4;

-- -----------------------------------------------------
-- 0. 重复检测（只读，先确认结果为空）
--    有结果时按 id 较小的保留，其余手工改名或软删。
-- -----------------------------------------------------
SELECT 'pg_data_source.code' AS resource, `code`, COUNT(*) AS dup_count,
       GROUP_CONCAT(`id` ORDER BY `id`) AS ids
FROM `free_page`.`pg_data_source`
WHERE `deleted` = 0 AND `code` IS NOT NULL AND `code` <> ''
GROUP BY `code` HAVING COUNT(*) > 1;

SELECT 'pg_variable.code' AS resource, `code`, COUNT(*) AS dup_count,
       GROUP_CONCAT(`id` ORDER BY `id`) AS ids
FROM `free_page`.`pg_variable`
WHERE `deleted` = 0 AND `code` IS NOT NULL AND `code` <> ''
GROUP BY `code` HAVING COUNT(*) > 1;

SELECT 'pg_dict.dict_type' AS resource, `dict_type`, COUNT(*) AS dup_count,
       GROUP_CONCAT(`id` ORDER BY `id`) AS ids
FROM `free_page`.`pg_dict`
WHERE `deleted` = 0 AND `dict_type` IS NOT NULL AND `dict_type` <> ''
GROUP BY `dict_type` HAVING COUNT(*) > 1;

-- -----------------------------------------------------
-- 1. free_page.pg_data_source.code
-- -----------------------------------------------------
SET @idx_exists = (
    SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = 'free_page'
      AND TABLE_NAME = 'pg_data_source'
      AND INDEX_NAME = 'uk_code_active'
);
SET @ddl = IF(@idx_exists = 0,
    'ALTER TABLE `free_page`.`pg_data_source` ADD UNIQUE KEY `uk_code_active` ((IF(`deleted` = 0, `code`, NULL)))',
    'SELECT 1');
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
SET @ddl = IF(@idx_exists = 0,
    'ALTER TABLE `free_page`.`pg_variable` ADD UNIQUE KEY `uk_code_active` ((IF(`deleted` = 0, `code`, NULL)))',
    'SELECT 1');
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
SET @ddl = IF(@idx_exists = 0,
    'ALTER TABLE `free_page`.`pg_dict` ADD UNIQUE KEY `uk_dict_type_active` ((IF(`deleted` = 0, `dict_type`, NULL)))',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
