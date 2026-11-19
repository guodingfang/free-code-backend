-- =====================================================
-- V8: free-knowledge 初始化（P0 知识底座）
--
-- 新建独立库 free_knowledge，不与 free_page / free_system 共表。
-- 结构化元数据进 MySQL，原始 Markdown / 页面逻辑快照进 Mongo（free_knowledge）。
--
-- 检索：MySQL 8 InnoDB FULLTEXT + ngram 解析器（默认 ngram_token_size=2），
--       不引入 Elasticsearch。FULLTEXT 只做关键词召回，P1 再叠加 Qdrant 向量检索。
--
-- 约定（与仓库其它库一致）：
--   id           BIGINT 雪花（MyBatis-Plus assign_id）
--   deleted      TINYINT 0 正常 / 1 已删
--   created_at / updated_at  DATETIME，自动维护
--   软删下的唯一约束用函数索引 IF(deleted = 0, ..., NULL)，已删行取 NULL 不参与唯一性。
-- =====================================================

SET NAMES utf8mb4;
SET CHARACTER SET utf8mb4;

CREATE DATABASE IF NOT EXISTS `free_knowledge` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE `free_knowledge`;

-- -----------------------------------------------------
-- 1. 文档主档
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `rq_document` (
    `id` BIGINT NOT NULL,
    `code` VARCHAR(64) NOT NULL COMMENT '文档编码，导入时生成，创建后不可改',
    `title` VARCHAR(255) NOT NULL,
    `doc_type` VARCHAR(32) NOT NULL DEFAULT 'other'
        COMMENT 'requirement 需求 / design 设计 / metric 指标说明 / other 其它',
    `source_type` VARCHAR(20) NOT NULL DEFAULT 'manual'
        COMMENT 'manual 粘贴导入 / api 接口写入 / upload 文件上传 / confluence 页面同步',
    `source_ref` VARCHAR(255) DEFAULT NULL
        COMMENT '来源定位：upload=原始文件名 / confluence=pageId',
    `source_space` VARCHAR(64) DEFAULT NULL COMMENT 'Confluence spaceKey',
    `source_version` VARCHAR(64) DEFAULT NULL
        COMMENT '来源版本：confluence=页面版本号 / upload=文件 sha256 前 16 位',
    `module_id` BIGINT DEFAULT NULL COMMENT '归属模块，NULL 表示全局',
    `status` VARCHAR(20) NOT NULL DEFAULT 'active' COMMENT 'draft / active / archived',
    `sensitivity` VARCHAR(20) NOT NULL DEFAULT 'internal' COMMENT 'public / internal / confidential',
    `owner_id` BIGINT DEFAULT NULL,
    `owner_name` VARCHAR(100) DEFAULT NULL COMMENT '操作者用户名快照',
    `tags` JSON DEFAULT NULL,
    `current_version` INT NOT NULL DEFAULT 0,
    `deleted` TINYINT NOT NULL DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_code_active` ((IF(`deleted` = 0, `code`, NULL))),
    KEY `idx_module_status` (`module_id`, `status`),
    KEY `idx_owner` (`owner_id`),
    KEY `idx_doc_type` (`doc_type`),
    KEY `idx_source` (`source_type`, `source_ref`),
    KEY `idx_source_space` (`source_type`, `source_space`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='知识文档主档';

-- -----------------------------------------------------
-- 2. 文档版本
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `rq_document_version` (
    `id` BIGINT NOT NULL,
    `document_id` BIGINT NOT NULL,
    `version` INT NOT NULL,
    `content_ref` VARCHAR(100) DEFAULT NULL COMMENT 'Mongo rq_doc_contents._id',
    `content_hash` CHAR(64) NOT NULL COMMENT 'sha256(rawText + parserVersion + chunkerVersion)',
    `char_count` INT NOT NULL DEFAULT 0,
    `heading_count` INT NOT NULL DEFAULT 0,
    `chunk_count` INT NOT NULL DEFAULT 0,
    -- OCR（P2）：扫描件 PDF / 图片的原件与页数，见 V20（V20 字典序早于本文件，故此处直接建列）
    `page_count` INT DEFAULT NULL COMMENT '页数：PDF 页数 / 单图 1 / 其它 NULL',
    `parser_version` VARCHAR(32) NOT NULL DEFAULT 'md-v1',
    `chunker_version` VARCHAR(32) NOT NULL DEFAULT 'chunk-v1',
    `original_ref` VARCHAR(100) DEFAULT NULL COMMENT 'GridFS 原件 id（bucket rq_doc_originals）',
    `original_size` BIGINT DEFAULT NULL COMMENT '原件字节数',
    `original_sha256` CHAR(64) DEFAULT NULL COMMENT '原件 sha256（OCR 缓存 / 去重键）',
    `ingest_status` VARCHAR(20) NOT NULL DEFAULT 'pending'
        COMMENT 'pending / chunked / embedded / failed',
    `error_message` VARCHAR(1000) DEFAULT NULL,
    `operator_id` BIGINT DEFAULT NULL,
    `operator` VARCHAR(100) DEFAULT NULL,
    `deleted` TINYINT NOT NULL DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_document_version` (`document_id`, `version`),
    UNIQUE KEY `uk_document_hash` (`document_id`, `content_hash`),
    KEY `idx_content_hash` (`content_hash`),
    KEY `idx_ingest_status` (`ingest_status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='知识文档版本（每次内容变化新建）';

-- -----------------------------------------------------
-- 3. 文档切块（检索单元）
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `rq_chunk` (
    `id` BIGINT NOT NULL,
    `document_id` BIGINT NOT NULL,
    `version` INT NOT NULL,
    `chunk_no` INT NOT NULL COMMENT '同一文档版本内的序号，从 1 开始',
    `chunk_type` VARCHAR(32) NOT NULL DEFAULT 'narrative'
        COMMENT 'requirement / metric_def / acceptance / table / narrative',
    `heading_path` VARCHAR(500) DEFAULT NULL COMMENT '标题路径，如 “2. 指标定义 > 2.1 合约电量”',
    -- OCR（P2）：命中切块能定位到 PDF 页；非 OCR 文档为 NULL。见 V21
    `page_start` INT DEFAULT NULL COMMENT '起始页（1 起），非 OCR 文档为 NULL',
    `page_end` INT DEFAULT NULL COMMENT '结束页（1 起），跨页块取最大值',
    `text` MEDIUMTEXT NOT NULL,
    `text_len` INT NOT NULL DEFAULT 0,
    `module_id` BIGINT DEFAULT NULL,
    `page_ids` JSON DEFAULT NULL,
    `metric_codes` JSON DEFAULT NULL,
    `tags` JSON DEFAULT NULL,
    `sensitivity` VARCHAR(20) NOT NULL DEFAULT 'internal',
    `content_hash` CHAR(64) DEFAULT NULL,
    `embedding_status` VARCHAR(20) NOT NULL DEFAULT 'none' COMMENT 'none / pending / embedded / failed',
    `embedding_model` VARCHAR(64) DEFAULT NULL,
    `embedding_dim` INT DEFAULT NULL,
    `vector_id` VARCHAR(100) DEFAULT NULL COMMENT 'Qdrant point id（P1）',
    `deleted` TINYINT NOT NULL DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_doc_version_chunk` (`document_id`, `version`, `chunk_no`),
    KEY `idx_doc_version` (`document_id`, `version`),
    KEY `idx_module` (`module_id`),
    KEY `idx_chunk_type` (`chunk_type`),
    KEY `idx_embedding_status` (`embedding_status`),
    KEY `idx_doc_page` (`document_id`, `version`, `page_start`),
    FULLTEXT KEY `ft_heading_text` (`heading_path`, `text`) WITH PARSER ngram
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='文档切块（P0 关键词检索单元）';

-- -----------------------------------------------------
-- 4. 指标
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `rq_metric` (
    `id` BIGINT NOT NULL,
    `code` VARCHAR(64) NOT NULL COMMENT '指标编码，唯一且创建后不可改',
    `name` VARCHAR(200) NOT NULL,
    `definition` TEXT COMMENT '口径描述',
    `unit` VARCHAR(32) DEFAULT NULL COMMENT 'MWh / 元/MWh / %',
    `calc_mode` VARCHAR(32) NOT NULL DEFAULT 'remote'
        COMMENT 'remote 三方接口 / local 本地公式（平台暂不执行）/ metric_service 指标服务',
    `formula_ref` TEXT COMMENT '公式文本或外部引用',
    `granularity` VARCHAR(20) DEFAULT NULL COMMENT 'day / month / year',
    `dimensions` JSON DEFAULT NULL COMMENT '["month","tradeType","region"]',
    `module_id` BIGINT DEFAULT NULL,
    `owner_id` BIGINT DEFAULT NULL,
    `owner_name` VARCHAR(100) DEFAULT NULL,
    `status` VARCHAR(20) NOT NULL DEFAULT 'active' COMMENT 'active / archived',
    `deleted` TINYINT NOT NULL DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_metric_code_active` ((IF(`deleted` = 0, `code`, NULL))),
    KEY `idx_module` (`module_id`),
    KEY `idx_status` (`status`),
    FULLTEXT KEY `ft_name_definition` (`name`, `definition`) WITH PARSER ngram
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='指标定义';

-- -----------------------------------------------------
-- 5. 指标 ↔ 数据源（含字段映射）
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `rq_metric_datasource` (
    `id` BIGINT NOT NULL,
    `metric_id` BIGINT NOT NULL,
    `data_source_id` BIGINT NOT NULL COMMENT 'free-page pg_data_source.id',
    `data_source_code` VARCHAR(64) DEFAULT NULL COMMENT '冗余快照，便于展示与漂移检测',
    `field_mapping` JSON DEFAULT NULL COMMENT '{"x":"month","y":"balance"}，字段必须来自数据源 result',
    `env` VARCHAR(20) NOT NULL DEFAULT 'prod' COMMENT 'test / pre / prod',
    `priority` INT NOT NULL DEFAULT 0,
    `status` TINYINT NOT NULL DEFAULT 1,
    `deleted` TINYINT NOT NULL DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_metric_ds_env_active`
        ((IF(`deleted` = 0, CONCAT(`metric_id`, '/', `data_source_id`, '/', `env`), NULL))),
    KEY `idx_metric` (`metric_id`),
    KEY `idx_data_source` (`data_source_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='指标与数据源绑定';

-- -----------------------------------------------------
-- 6. 需求 ↔ 页面
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `rq_doc_page_link` (
    `id` BIGINT NOT NULL,
    `document_id` BIGINT NOT NULL,
    `doc_version` INT DEFAULT NULL COMMENT '关联时的文档版本，NULL 表示始终指向当前版本',
    `page_id` BIGINT NOT NULL,
    `page_version` INT DEFAULT NULL COMMENT '关联时的页面版本，NULL 表示页面本身',
    `relation_type` VARCHAR(20) NOT NULL DEFAULT 'implements'
        COMMENT 'implements 实现 / mentions 提及 / affects 影响',
    `confidence` DECIMAL(5,4) DEFAULT NULL,
    `source` VARCHAR(20) NOT NULL DEFAULT 'manual' COMMENT 'manual / auto',
    `deleted` TINYINT NOT NULL DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_doc_page_rel_active`
        ((IF(`deleted` = 0, CONCAT(`document_id`, '/', `page_id`, '/', `relation_type`), NULL))),
    KEY `idx_document` (`document_id`),
    KEY `idx_page` (`page_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='需求文档与页面关联';

-- -----------------------------------------------------
-- 7. 需求 ↔ 指标
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `rq_doc_metric_link` (
    `id` BIGINT NOT NULL,
    `document_id` BIGINT NOT NULL,
    `doc_version` INT DEFAULT NULL,
    `metric_id` BIGINT NOT NULL,
    `relation_type` VARCHAR(20) NOT NULL DEFAULT 'defines'
        COMMENT 'defines 定义 / uses 使用 / acceptance 验收',
    `evidence_chunk_id` BIGINT DEFAULT NULL COMMENT '证据切块 rq_chunk.id',
    `confidence` DECIMAL(5,4) DEFAULT NULL COMMENT '自动匹配置信度 0–1',
    `source` VARCHAR(20) NOT NULL DEFAULT 'manual' COMMENT 'manual / auto',
    `status` VARCHAR(20) NOT NULL DEFAULT 'confirmed' COMMENT 'suggested / confirmed / rejected',
    `deleted` TINYINT NOT NULL DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_doc_metric_rel_active`
        ((IF(`deleted` = 0, CONCAT(`document_id`, '/', `metric_id`, '/', `relation_type`), NULL))),
    KEY `idx_document` (`document_id`),
    KEY `idx_metric` (`metric_id`),
    KEY `idx_chunk` (`evidence_chunk_id`),
    KEY `idx_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='需求文档与指标关联';

-- -----------------------------------------------------
-- 7.1 待建指标候选
-- -----------------------------------------------------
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

-- -----------------------------------------------------
-- 8. 页面逻辑索引
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `rq_page_index` (
    `id` BIGINT NOT NULL,
    `page_id` BIGINT NOT NULL,
    `page_name` VARCHAR(200) DEFAULT NULL,
    `module_id` BIGINT DEFAULT NULL,
    `published_version` INT DEFAULT NULL,
    `schema_ref` VARCHAR(100) DEFAULT NULL COMMENT 'Mongo rq_page_logic._id',
    `schema_hash` CHAR(64) DEFAULT NULL,
    `summary` TEXT COMMENT '可检索摘要',
    `element_types` JSON DEFAULT NULL,
    `api_codes` JSON DEFAULT NULL,
    `dict_types` JSON DEFAULT NULL,
    `variable_codes` JSON DEFAULT NULL,
    `data_source_codes` JSON DEFAULT NULL,
    `component_count` INT NOT NULL DEFAULT 0,
    `last_indexed_at` DATETIME DEFAULT NULL,
    `deleted` TINYINT NOT NULL DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_page` (`page_id`),
    KEY `idx_module` (`module_id`),
    KEY `idx_schema_hash` (`schema_hash`),
    FULLTEXT KEY `ft_page_summary` (`page_name`, `summary`) WITH PARSER ngram
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='页面逻辑摘要索引（从 PageSchema 派生）';

-- -----------------------------------------------------
-- 9. 组件能力（P0 建表，等 free-ai 接入时填充）
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `rq_component_capability` (
    `id` BIGINT NOT NULL,
    `type` VARCHAR(64) NOT NULL COMMENT '组件 code，对应 PageSchema element.type',
    `name` VARCHAR(100) DEFAULT NULL,
    `group_name` VARCHAR(50) DEFAULT NULL,
    `source` VARCHAR(20) DEFAULT NULL COMMENT 'system / composite / business',
    `semantic_desc` TEXT COMMENT '语义描述，给模型看',
    `use_when` TEXT COMMENT '适用场景',
    `contract` JSON DEFAULT NULL COMMENT '机器可读契约（由组件描述符派生）: {props,events,slots,binding,styleDefaults,examples}',
    `child_types` JSON DEFAULT NULL,
    `schema_version` VARCHAR(20) NOT NULL DEFAULT '1.0',
    `schema_source` VARCHAR(20) DEFAULT NULL COMMENT 'registry / derived / manual',
    `confidence` DECIMAL(5,4) DEFAULT NULL,
    `synced_at` DATETIME DEFAULT NULL,
    `deleted` TINYINT NOT NULL DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_type_active` ((IF(`deleted` = 0, `type`, NULL))),
    KEY `idx_group` (`group_name`),
    FULLTEXT KEY `ft_capability` (`name`, `semantic_desc`, `use_when`) WITH PARSER ngram
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='组件能力物化（供 AI 规划/生成）';

-- -----------------------------------------------------
-- 10. 任务记录
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `rq_job` (
    `id` BIGINT NOT NULL,
    `job_type` VARCHAR(32) NOT NULL COMMENT 'ingest / reindex / page_index / embed / plan / generate / repair',
    `biz_id` BIGINT DEFAULT NULL COMMENT '业务主键（文档 id / 页面 id 等）',
    `status` VARCHAR(20) NOT NULL DEFAULT 'queued'
        COMMENT 'queued / running / waiting_confirm / succeeded / failed',
    `stage` VARCHAR(32) DEFAULT NULL,
    `user_id` BIGINT DEFAULT NULL,
    `username` VARCHAR(100) DEFAULT NULL,
    `module_id` BIGINT DEFAULT NULL,
    `page_id` BIGINT DEFAULT NULL,
    `input_ref` VARCHAR(100) DEFAULT NULL,
    `output_ref` VARCHAR(100) DEFAULT NULL,
    `error_code` VARCHAR(64) DEFAULT NULL,
    `error_message` VARCHAR(1000) DEFAULT NULL,
    `attempts` INT NOT NULL DEFAULT 0,
    `token_in` INT NOT NULL DEFAULT 0,
    `token_out` INT NOT NULL DEFAULT 0,
    `latency_ms` BIGINT DEFAULT NULL,
    `started_at` DATETIME DEFAULT NULL,
    `finished_at` DATETIME DEFAULT NULL,
    `deleted` TINYINT NOT NULL DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_type_status` (`job_type`, `status`),
    KEY `idx_user_time` (`user_id`, `created_at`),
    KEY `idx_biz` (`biz_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='知识域任务记录';
