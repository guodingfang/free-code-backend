-- 待建指标候选（P2）
--
-- 文档导入 / 重建时，从正文里抽取疑似指标名（XX率、XX量、XX均价、XX余额…），
-- 与已有指标去重后写入本表，前端「待建指标」列表人工确认并一键创建。
--
-- 说明：
--   1. 只存候选，不自动创建指标；创建后 status=created 并回填 metric_id。
--   2. (document_id, normalized_name) 唯一，重复导入只更新置信度与证据。
--   3. 全新数据卷的最终结构已写进 V8__init_knowledge.sql；本脚本服务已有数据卷。
--
-- 执行：docker exec -i free-mysql mysql -uroot -proot < sql/V14__metric_suggestion.sql

-- 容器内 mysql 客户端默认 character_set_client=latin1，不加这行中文注释会被双重编码成乱码
SET NAMES utf8mb4;

USE `free_knowledge`;

CREATE TABLE IF NOT EXISTS `rq_metric_suggestion` (
    `id` BIGINT NOT NULL,
    `document_id` BIGINT NOT NULL,
    `doc_version` INT DEFAULT NULL,
    `chunk_id` BIGINT DEFAULT NULL COMMENT '证据切块 rq_chunk.id',
    `name` VARCHAR(200) NOT NULL COMMENT '候选指标名（原文）',
    `normalized_name` VARCHAR(200) NOT NULL COMMENT '归一化名称，用于去重',
    `unit_hint` VARCHAR(32) DEFAULT NULL COMMENT '根据后缀猜测的单位',
    `definition_snippet` TEXT COMMENT '证据上下文（≤500 字）',
    `confidence` DECIMAL(5,4) DEFAULT NULL,
    `frequency` INT NOT NULL DEFAULT 1 COMMENT '同一文档内出现次数',
    `status` VARCHAR(20) NOT NULL DEFAULT 'pending'
        COMMENT 'pending 待建 / created 已建 / ignored 已忽略',
    `metric_id` BIGINT DEFAULT NULL COMMENT 'created 后指向 rq_metric.id',
    `source` VARCHAR(20) NOT NULL DEFAULT 'auto',
    `deleted` TINYINT NOT NULL DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_doc_name_active`
        ((IF(`deleted` = 0, CONCAT(`document_id`, '/', `normalized_name`), NULL))),
    KEY `idx_document` (`document_id`),
    KEY `idx_status` (`status`),
    KEY `idx_metric` (`metric_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='待建指标候选';
