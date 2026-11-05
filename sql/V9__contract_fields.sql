-- =====================================================
-- V9: 契约字段补充（P0 联调）
--
-- 1) free_page.pg_data_source.contract
--    数据源契约：请求 / 响应样例与字段类型，供知识域字段映射校验与 AI 生成时理解返回结构。
--    可空；仅 detail 返回，列表不返回。
--
-- 2) free_knowledge.rq_metric_datasource.field_mappings
--    新版数组字段映射 [{sourcePath, metricField, transform}]，
--    与旧版 field_mapping Map 并存（新字段优先，旧字段保留兼容）。
--
-- 幂等：MySQL 不支持 ADD COLUMN IF NOT EXISTS，这里查 information_schema 后再执行。
-- 注意：sql/ 目录只在 MySQL 数据卷为空时由 initdb 执行；已有库需手工执行本脚本：
--   docker exec -i free-mysql mysql -uroot -proot < sql/V9__contract_fields.sql
-- =====================================================

SET NAMES utf8mb4;

-- -----------------------------------------------------
-- 1. free_page.pg_data_source.contract
-- -----------------------------------------------------
SET @col_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'free_page'
      AND TABLE_NAME = 'pg_data_source'
      AND COLUMN_NAME = 'contract'
);
SET @ddl = IF(@col_exists = 0,
    'ALTER TABLE `free_page`.`pg_data_source` ADD COLUMN `contract` JSON DEFAULT NULL COMMENT ''数据契约：request / responseData 样例与字段类型'' AFTER `interceptors`',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- 2. free_knowledge.rq_metric_datasource.field_mappings
-- -----------------------------------------------------
SET @col_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'free_knowledge'
      AND TABLE_NAME = 'rq_metric_datasource'
      AND COLUMN_NAME = 'field_mappings'
);
SET @ddl = IF(@col_exists = 0,
    'ALTER TABLE `free_knowledge`.`rq_metric_datasource` ADD COLUMN `field_mappings` JSON DEFAULT NULL COMMENT ''字段映射数组 [{sourcePath, metricField, transform}]'' AFTER `field_mapping`',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
