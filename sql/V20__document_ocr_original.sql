-- V20: OCR 原件与页数（扫描件异步重试 / 页数统计）
-- 幂等：列已存在时跳过，便于已有数据卷手工执行。
-- 全新数据卷由 V8 建表，本脚本补上 OCR 相关列；
-- 已有数据卷执行：docker exec -i free-mysql mysql -uroot -proot < sql/V20__document_ocr_original.sql

-- 容器内 mysql 客户端默认 character_set_client=latin1，不加这行中文注释会被双重编码成乱码
SET NAMES utf8mb4;

SET @rq_document_version_exists := (
    SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_document_version'
);

-- original_ref：Mongo GridFS 原件 id（bucket rq_doc_originals）
SET @column_exists := (
    SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_document_version'
      AND column_name = 'original_ref'
);
SET @sql := IF(@rq_document_version_exists > 0 AND @column_exists = 0,
    'ALTER TABLE `free_knowledge`.`rq_document_version` ADD COLUMN `original_ref` VARCHAR(100) DEFAULT NULL COMMENT ''GridFS 原件 id（bucket rq_doc_originals）'' AFTER `chunker_version`',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- original_size：原件字节数
SET @column_exists := (
    SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_document_version'
      AND column_name = 'original_size'
);
SET @sql := IF(@rq_document_version_exists > 0 AND @column_exists = 0,
    'ALTER TABLE `free_knowledge`.`rq_document_version` ADD COLUMN `original_size` BIGINT DEFAULT NULL COMMENT ''原件字节数'' AFTER `original_ref`',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- original_sha256：原件 sha256，用作 OCR 缓存与去重键
SET @column_exists := (
    SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_document_version'
      AND column_name = 'original_sha256'
);
SET @sql := IF(@rq_document_version_exists > 0 AND @column_exists = 0,
    'ALTER TABLE `free_knowledge`.`rq_document_version` ADD COLUMN `original_sha256` CHAR(64) DEFAULT NULL COMMENT ''原件 sha256（OCR 缓存 / 去重键）'' AFTER `original_size`',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- page_count：解析出的页数（PDF = 页数，图片 = 1，其它为 NULL）
SET @column_exists := (
    SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_document_version'
      AND column_name = 'page_count'
);
SET @sql := IF(@rq_document_version_exists > 0 AND @column_exists = 0,
    'ALTER TABLE `free_knowledge`.`rq_document_version` ADD COLUMN `page_count` INT DEFAULT NULL COMMENT ''页数：PDF 页数 / 单图 1 / 其它 NULL'' AFTER `chunk_count`',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @rq_document_version_exists := NULL;
SET @column_exists := NULL;
