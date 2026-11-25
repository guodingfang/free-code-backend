-- P2 文档来源追踪：上传文件名 / Confluence 页面定位与版本
-- ⚠️ MySQL 初始化脚本按文件名字典序执行，本文件会排在 V8__init_knowledge.sql 之前。
--    因此：1) 先保证库存在；2) 每项变更都先检查表/列/索引是否存在，不存在则跳过。
--    全新数据卷由 V8 直接建出三列两索引，本脚本无事可做；
--    已有数据卷手工执行：
--      docker exec -i free-mysql mysql -uroot -proot < sql/V12__document_source.sql

-- 容器内 mysql 客户端默认 character_set_client=latin1，不加这行中文注释会被双重编码成乱码
SET NAMES utf8mb4;

CREATE DATABASE IF NOT EXISTS `free_knowledge`
    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

SET @rq_document_exists := (
    SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_document'
);

-- source_ref
SET @column_exists := (
    SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_document'
      AND column_name = 'source_ref'
);
SET @sql := IF(@rq_document_exists > 0 AND @column_exists = 0,
    'ALTER TABLE `free_knowledge`.`rq_document` ADD COLUMN `source_ref` VARCHAR(255) DEFAULT NULL COMMENT ''来源定位：upload=原始文件名 / confluence=pageId'' AFTER `source_type`',
    'DO 0');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- source_space
SET @column_exists := (
    SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_document'
      AND column_name = 'source_space'
);
SET @sql := IF(@rq_document_exists > 0 AND @column_exists = 0,
    'ALTER TABLE `free_knowledge`.`rq_document` ADD COLUMN `source_space` VARCHAR(64) DEFAULT NULL COMMENT ''Confluence spaceKey'' AFTER `source_ref`',
    'DO 0');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- source_version
SET @column_exists := (
    SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_document'
      AND column_name = 'source_version'
);
SET @sql := IF(@rq_document_exists > 0 AND @column_exists = 0,
    'ALTER TABLE `free_knowledge`.`rq_document` ADD COLUMN `source_version` VARCHAR(64) DEFAULT NULL COMMENT ''来源版本：confluence=页面版本号 / upload=文件 sha256 前 16 位'' AFTER `source_space`',
    'DO 0');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- idx_source
SET @index_exists := (
    SELECT COUNT(*) FROM information_schema.statistics
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_document'
      AND index_name = 'idx_source'
);
SET @sql := IF(@rq_document_exists > 0 AND @index_exists = 0,
    'ALTER TABLE `free_knowledge`.`rq_document` ADD KEY `idx_source` (`source_type`, `source_ref`)',
    'DO 0');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- idx_source_space
SET @index_exists := (
    SELECT COUNT(*) FROM information_schema.statistics
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_document'
      AND index_name = 'idx_source_space'
);
SET @sql := IF(@rq_document_exists > 0 AND @index_exists = 0,
    'ALTER TABLE `free_knowledge`.`rq_document` ADD KEY `idx_source_space` (`source_type`, `source_space`)',
    'DO 0');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @rq_document_exists := NULL;
SET @column_exists := NULL;
SET @index_exists := NULL;
