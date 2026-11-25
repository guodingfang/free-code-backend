-- V21: 切块页码范围（扫描件引用溯源：命中后能定位到 PDF 页）
-- 幂等：列 / 索引已存在时跳过。
-- 已有数据卷执行：docker exec -i free-mysql mysql -uroot -proot < sql/V21__chunk_page_range.sql

-- 容器内 mysql 客户端默认 character_set_client=latin1，不加这行中文注释会被双重编码成乱码
SET NAMES utf8mb4;

SET @rq_chunk_exists := (
    SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_chunk'
);

-- page_start：该切块覆盖的起始页（1 起）；非 OCR 文档为 NULL
SET @column_exists := (
    SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_chunk'
      AND column_name = 'page_start'
);
SET @sql := IF(@rq_chunk_exists > 0 AND @column_exists = 0,
    'ALTER TABLE `free_knowledge`.`rq_chunk` ADD COLUMN `page_start` INT DEFAULT NULL COMMENT ''起始页（1 起），非 OCR 文档为 NULL'' AFTER `heading_path`',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- page_end：该切块覆盖的结束页；跨页块取最大值
SET @column_exists := (
    SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_chunk'
      AND column_name = 'page_end'
);
SET @sql := IF(@rq_chunk_exists > 0 AND @column_exists = 0,
    'ALTER TABLE `free_knowledge`.`rq_chunk` ADD COLUMN `page_end` INT DEFAULT NULL COMMENT ''结束页（1 起），跨页块取最大值'' AFTER `page_start`',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 按文档 + 页定位（原页图预览 / 页码跳转）
SET @index_exists := (
    SELECT COUNT(*) FROM information_schema.statistics
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_chunk'
      AND index_name = 'idx_doc_page'
);
SET @sql := IF(@rq_chunk_exists > 0 AND @index_exists = 0,
    'ALTER TABLE `free_knowledge`.`rq_chunk` ADD KEY `idx_doc_page` (`document_id`, `version`, `page_start`)',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @rq_chunk_exists := NULL;
SET @column_exists := NULL;
SET @index_exists := NULL;
