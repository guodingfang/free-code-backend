-- 指标关联自动发现（P2）
--
-- rq_doc_metric_link 增加三项元数据：
--   confidence  自动匹配的置信度（0–1），手工关联为 NULL
--   source      manual / auto
--   status      suggested 待确认 / confirmed 已确认 / rejected 已忽略
--
-- 说明：
--   1. 脚本必须可重复执行：MySQL 8 不支持 ADD COLUMN IF NOT EXISTS，这里查 information_schema
--      后再拼动态 SQL；列已存在时执行 DO 0（无副作用）。
--   2. 全新数据卷的最终结构已直接写进 V8__init_knowledge.sql；本脚本只服务已有数据卷。
--   3. 存量关联都是人工建立的，回填为 confirmed + manual。
--
-- ⚠️ 守卫必须同时判「表存在」与「列不存在」：
--    本脚本字典序排在 V8__init_knowledge.sql 之前，全新数据卷执行到这里时
--    rq_doc_metric_link 还没建出来。只查列是否存在会得到「列不存在」→ 生成 ALTER TABLE →
--    报 ERROR 1146 Table 'free_knowledge.rq_doc_metric_link' doesn't exist，
--    而 mysql 批处理遇错即停，整个初始化就此中止（实测全新卷复现，已修）。
--
-- 执行：docker exec -i free-mysql mysql -uroot -proot < sql/V13__metric_link_auto.sql

-- 迁移目标库：脚本可能被 docker-entrypoint 以「未选库」方式执行，因此显式 USE
-- 容器内 mysql 客户端默认 character_set_client=latin1，不加这行中文注释会被双重编码成乱码
SET NAMES utf8mb4;

USE `free_knowledge`;

SET @db := COALESCE(DATABASE(), 'free_knowledge');

SET @tbl_exists := (
    SELECT COUNT(*) FROM information_schema.TABLES
    WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'rq_doc_metric_link'
);

-- confidence
SET @sql := (
    SELECT IF(COUNT(*) = 0 AND @tbl_exists > 0,
              'ALTER TABLE `rq_doc_metric_link` ADD COLUMN `confidence` DECIMAL(5,4) DEFAULT NULL COMMENT ''自动匹配置信度 0–1'' AFTER `evidence_chunk_id`',
              'DO 0')
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'rq_doc_metric_link' AND COLUMN_NAME = 'confidence'
);
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- source
SET @sql := (
    SELECT IF(COUNT(*) = 0 AND @tbl_exists > 0,
              'ALTER TABLE `rq_doc_metric_link` ADD COLUMN `source` VARCHAR(20) NOT NULL DEFAULT ''manual'' COMMENT ''manual / auto'' AFTER `confidence`',
              'DO 0')
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'rq_doc_metric_link' AND COLUMN_NAME = 'source'
);
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- status
SET @sql := (
    SELECT IF(COUNT(*) = 0 AND @tbl_exists > 0,
              'ALTER TABLE `rq_doc_metric_link` ADD COLUMN `status` VARCHAR(20) NOT NULL DEFAULT ''confirmed'' COMMENT ''suggested / confirmed / rejected'' AFTER `source`',
              'DO 0')
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'rq_doc_metric_link' AND COLUMN_NAME = 'status'
);
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- idx_status
SET @sql := (
    SELECT IF(COUNT(*) = 0 AND @tbl_exists > 0,
              'ALTER TABLE `rq_doc_metric_link` ADD KEY `idx_status` (`status`)',
              'DO 0')
    FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'rq_doc_metric_link' AND INDEX_NAME = 'idx_status'
);
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 存量数据回填：此前没有自动发现能力，全部视为人工确认
SET @sql := IF(@tbl_exists > 0,
    'UPDATE `rq_doc_metric_link`
        SET `source` = ''manual'', `status` = ''confirmed''
      WHERE `source` IS NULL OR `source` = '''' OR `status` IS NULL OR `status` = ''''',
    'DO 0');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
