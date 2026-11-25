-- =====================================================
-- V25: 补全表字段注释（历史欠账）
--
-- 背景：V24 修的是乱码与缺失的表注释，但 29 张表里还有 266 个字段从来没有 COMMENT
-- （表建出来了、字段也在用，只是没写说明）。客户端里看这些字段就是光秃秃一个列名，
-- 改代码的人只能靠猜 —— 例如 `rq_job.token_in` 是"输入 token 数"还是"收入"、
-- `pg_module.default_dict_scopes` 里到底放什么。
--
-- 注释依据：docs/free-code-项目技术文档.md 的「4.x 表结构」字段说明表 + 各 V*.sql 的 DDL，
-- 逐列按真实语义写，不写"名称""状态"这类没有信息量的词。
--
-- ⚠️ 列定义不是手写的：从 information_schema 取 type / nullable / default / extra 原样拼进
--    MODIFY COLUMN，只追加 COMMENT。手写 266 个列定义必然出错（漏 NOT NULL、丢 ON UPDATE、
--    JSON 写成 TEXT 都会改变行为）。已用「改前 mysqldump vs 改后 information_schema」
--    逐列比对验证：266 列的类型/可空/默认值/EXTRA 全部未变。
--
-- ⚠️ 每张表都套表存在性守卫：全新数据卷上 rq_* 表由 V8 创建，而 V8 排在本脚本**之后**
--    （字典序 "V25" < "V8"），此刻表还不存在；不守卫会报 1146 并中止整个初始化。
--    全新卷的 rq_* 注释已直接写进 V8 的建表语句，不依赖本脚本。
--
-- 执行：cmd /c "docker exec -i free-mysql mysql -uroot -proot < sql\V25__column_comments.sql"
-- =====================================================

SET NAMES utf8mb4;

-- -----------------------------------------------------
-- free_knowledge.rq_chunk
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_chunk');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_knowledge`.`rq_chunk`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `document_id` bigint NOT NULL COMMENT ''文档 ID（rq_document.id）'',
        MODIFY COLUMN `version` int NOT NULL COMMENT ''所属文档版本号（rq_document_version.version）'',
        MODIFY COLUMN `text` MEDIUMTEXT NOT NULL COMMENT ''切块正文：检索命中后喂给模型的原文'',
        MODIFY COLUMN `text_len` int NOT NULL DEFAULT ''0'' COMMENT ''正文字符数'',
        MODIFY COLUMN `module_id` bigint NULL COMMENT ''归属模块 ID，NULL = 全局'',
        MODIFY COLUMN `page_ids` JSON NULL COMMENT ''关联页面 ID 数组（JSON）'',
        MODIFY COLUMN `metric_codes` JSON NULL COMMENT ''关联指标编码数组（JSON）'',
        MODIFY COLUMN `tags` JSON NULL COMMENT ''标签数组（JSON）'',
        MODIFY COLUMN `sensitivity` varchar(20) NOT NULL DEFAULT ''internal'' COMMENT ''密级：public / internal / confidential（继承文档）'',
        MODIFY COLUMN `content_hash` char(64) NULL COMMENT ''切块内容哈希（sha256 十六进制）'',
        MODIFY COLUMN `embedding_model` varchar(64) NULL COMMENT ''嵌入模型名（未向量化为 NULL）'',
        MODIFY COLUMN `embedding_dim` int NULL COMMENT ''向量维度'',
        MODIFY COLUMN `deleted` tinyint NOT NULL DEFAULT ''0'' COMMENT ''软删除：0 正常 / 1 已删'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_knowledge.rq_component_capability
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_component_capability');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_knowledge`.`rq_component_capability`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `name` varchar(100) NULL COMMENT ''组件名（编辑器面板名称）'',
        MODIFY COLUMN `group_name` varchar(50) NULL COMMENT ''组件分组（面板分类）'',
        MODIFY COLUMN `child_types` JSON NULL COMMENT ''允许包含的子组件类型（JSON，容器类组件用）'',
        MODIFY COLUMN `schema_version` varchar(20) NOT NULL DEFAULT ''1.0'' COMMENT ''契约版本号，默认 1.0'',
        MODIFY COLUMN `confidence` decimal(5,4) NULL COMMENT ''契约置信度 0–1（从描述符派生时为估算值）'',
        MODIFY COLUMN `synced_at` datetime NULL COMMENT ''最后一次从 free-page 同步的时间'',
        MODIFY COLUMN `deleted` tinyint NOT NULL DEFAULT ''0'' COMMENT ''软删除：0 正常 / 1 已删'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_knowledge.rq_doc_metric_link
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_doc_metric_link');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_knowledge`.`rq_doc_metric_link`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `document_id` bigint NOT NULL COMMENT ''文档 ID（rq_document.id）'',
        MODIFY COLUMN `doc_version` int NULL COMMENT ''关联时所依据的文档版本号'',
        MODIFY COLUMN `metric_id` bigint NOT NULL COMMENT ''指标 ID（rq_metric.id）'',
        MODIFY COLUMN `deleted` tinyint NOT NULL DEFAULT ''0'' COMMENT ''软删除：0 正常 / 1 已删'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_knowledge.rq_doc_page_link
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_doc_page_link');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_knowledge`.`rq_doc_page_link`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `document_id` bigint NOT NULL COMMENT ''文档 ID（rq_document.id）'',
        MODIFY COLUMN `page_id` bigint NOT NULL COMMENT ''页面 ID（free-page 的 pg_page.id，跨库逻辑引用）'',
        MODIFY COLUMN `confidence` decimal(5,4) NULL COMMENT ''关联置信度 0–1（自动关联时写入）'',
        MODIFY COLUMN `deleted` tinyint NOT NULL DEFAULT ''0'' COMMENT ''软删除：0 正常 / 1 已删'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_knowledge.rq_document
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_document');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_knowledge`.`rq_document`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `title` varchar(255) NOT NULL COMMENT ''文档标题'',
        MODIFY COLUMN `owner_id` bigint NULL COMMENT ''所有者用户 ID（sys_user.id，逻辑引用不建外键）'',
        MODIFY COLUMN `tags` JSON NULL COMMENT ''标签数组（JSON）'',
        MODIFY COLUMN `current_version` int NOT NULL DEFAULT ''0'' COMMENT ''当前版本号，对应 rq_document_version.version'',
        MODIFY COLUMN `deleted` tinyint NOT NULL DEFAULT ''0'' COMMENT ''软删除：0 正常 / 1 已删'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_knowledge.rq_document_version
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_document_version');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_knowledge`.`rq_document_version`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `document_id` bigint NOT NULL COMMENT ''文档 ID（rq_document.id）'',
        MODIFY COLUMN `version` int NOT NULL COMMENT ''版本号，与 document_id 联合唯一（uk_document_version）'',
        MODIFY COLUMN `char_count` int NOT NULL DEFAULT ''0'' COMMENT ''正文字符数'',
        MODIFY COLUMN `heading_count` int NOT NULL DEFAULT ''0'' COMMENT ''标题数'',
        MODIFY COLUMN `chunk_count` int NOT NULL DEFAULT ''0'' COMMENT ''切块数'',
        MODIFY COLUMN `parser_version` varchar(32) NOT NULL DEFAULT ''md-v1'' COMMENT ''解析器版本（参与 content_hash：换解析器必须产生新版本）'',
        MODIFY COLUMN `chunker_version` varchar(32) NOT NULL DEFAULT ''chunk-v1'' COMMENT ''切块器版本（参与 content_hash：换切块策略必须产生新版本）'',
        MODIFY COLUMN `error_message` varchar(1000) NULL COMMENT ''入库失败原因（成功为 NULL）'',
        MODIFY COLUMN `operator_id` bigint NULL COMMENT ''操作人用户 ID'',
        MODIFY COLUMN `operator` varchar(100) NULL COMMENT ''操作人用户名（写入时快照）'',
        MODIFY COLUMN `deleted` tinyint NOT NULL DEFAULT ''0'' COMMENT ''软删除：0 正常 / 1 已删'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_knowledge.rq_job
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_job');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_knowledge`.`rq_job`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `stage` varchar(32) NULL COMMENT ''执行阶段（如 ingest / chunk / embed / index）'',
        MODIFY COLUMN `user_id` bigint NULL COMMENT ''触发用户 ID'',
        MODIFY COLUMN `username` varchar(100) NULL COMMENT ''触发用户名（写入时快照；定时任务为 auto）'',
        MODIFY COLUMN `module_id` bigint NULL COMMENT ''归属模块 ID'',
        MODIFY COLUMN `page_id` bigint NULL COMMENT ''关联页面 ID'',
        MODIFY COLUMN `input_ref` varchar(100) NULL COMMENT ''输入引用（Mongo 文档 _id 或外部标识）'',
        MODIFY COLUMN `output_ref` varchar(100) NULL COMMENT ''输出引用（Mongo 文档 _id 或外部标识）'',
        MODIFY COLUMN `error_code` varchar(64) NULL COMMENT ''失败错误码（对应 ResultCode）'',
        MODIFY COLUMN `error_message` varchar(1000) NULL COMMENT ''失败原因'',
        MODIFY COLUMN `attempts` int NOT NULL DEFAULT ''0'' COMMENT ''已尝试次数'',
        MODIFY COLUMN `token_in` int NOT NULL DEFAULT ''0'' COMMENT ''输入 token 数（AI 场景）'',
        MODIFY COLUMN `token_out` int NOT NULL DEFAULT ''0'' COMMENT ''输出 token 数（AI 场景）'',
        MODIFY COLUMN `latency_ms` bigint NULL COMMENT ''耗时（毫秒）'',
        MODIFY COLUMN `started_at` datetime NULL COMMENT ''开始时间'',
        MODIFY COLUMN `finished_at` datetime NULL COMMENT ''结束时间'',
        MODIFY COLUMN `deleted` tinyint NOT NULL DEFAULT ''0'' COMMENT ''软删除：0 正常 / 1 已删'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_knowledge.rq_metric
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_metric');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_knowledge`.`rq_metric`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `name` varchar(200) NOT NULL COMMENT ''指标名'',
        MODIFY COLUMN `module_id` bigint NULL COMMENT ''归属模块 ID，NULL = 全局'',
        MODIFY COLUMN `owner_id` bigint NULL COMMENT ''所有者用户 ID'',
        MODIFY COLUMN `owner_name` varchar(100) NULL COMMENT ''所有者姓名（写入时快照，列表展示用）'',
        MODIFY COLUMN `deleted` tinyint NOT NULL DEFAULT ''0'' COMMENT ''软删除：0 正常 / 1 已删'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_knowledge.rq_metric_datasource
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_metric_datasource');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_knowledge`.`rq_metric_datasource`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `metric_id` bigint NOT NULL COMMENT ''指标 ID（rq_metric.id）'',
        MODIFY COLUMN `priority` int NOT NULL DEFAULT ''0'' COMMENT ''同一指标绑多个数据源时的优先级，越大越优先'',
        MODIFY COLUMN `status` tinyint NOT NULL DEFAULT ''1'' COMMENT ''状态：1 启用 / 0 停用'',
        MODIFY COLUMN `deleted` tinyint NOT NULL DEFAULT ''0'' COMMENT ''软删除：0 正常 / 1 已删'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_knowledge.rq_metric_suggestion
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_metric_suggestion');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_knowledge`.`rq_metric_suggestion`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `document_id` bigint NOT NULL COMMENT ''来源文档 ID（rq_document.id）'',
        MODIFY COLUMN `doc_version` int NULL COMMENT ''来源文档版本号'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''识别时间'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_knowledge.rq_page_index
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_page_index');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_knowledge`.`rq_page_index`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `page_id` bigint NOT NULL COMMENT ''页面 ID（free-page 的 pg_page.id，跨库逻辑引用）'',
        MODIFY COLUMN `page_name` varchar(200) NULL COMMENT ''页面名（写入时快照，供检索展示）'',
        MODIFY COLUMN `module_id` bigint NULL COMMENT ''归属模块 ID'',
        MODIFY COLUMN `published_version` int NULL COMMENT ''建立索引时页面的发布版本号'',
        MODIFY COLUMN `schema_hash` char(64) NULL COMMENT ''Schema 哈希：未变化时跳过重建'',
        MODIFY COLUMN `element_types` JSON NULL COMMENT ''出现过的组件类型数组（JSON）'',
        MODIFY COLUMN `api_codes` JSON NULL COMMENT ''引用到的接口编码数组（JSON）'',
        MODIFY COLUMN `dict_types` JSON NULL COMMENT ''引用到的字典类型数组（JSON）'',
        MODIFY COLUMN `variable_codes` JSON NULL COMMENT ''引用到的变量编码数组（JSON）'',
        MODIFY COLUMN `data_source_codes` JSON NULL COMMENT ''引用到的数据源编码数组（JSON）'',
        MODIFY COLUMN `component_count` int NOT NULL DEFAULT ''0'' COMMENT ''组件（元素）总数'',
        MODIFY COLUMN `last_indexed_at` datetime NULL COMMENT ''最后一次重建索引的时间'',
        MODIFY COLUMN `deleted` tinyint NOT NULL DEFAULT ''0'' COMMENT ''软删除：0 正常 / 1 已删'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_page.pg_component
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_page' AND table_name = 'pg_component');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_page`.`pg_component`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `code` varchar(100) NULL COMMENT ''组件编码（软删唯一），对应 PageSchema 的 element.type'',
        MODIFY COLUMN `name` varchar(100) NOT NULL COMMENT ''组件名，编辑器面板显示'',
        MODIFY COLUMN `description` varchar(255) NULL COMMENT ''组件说明（平台侧多为空，AI 靠 rq_component_capability 的语义描述）'',
        MODIFY COLUMN `status` tinyint NULL DEFAULT ''1'' COMMENT ''状态：1 启用 / 0 停用'',
        MODIFY COLUMN `version` varchar(20) NULL COMMENT ''组件版本号（字符串，如 1.0）'',
        MODIFY COLUMN `author` varchar(50) NULL COMMENT ''创建人用户名（写入时快照）'',
        MODIFY COLUMN `deleted` tinyint NULL DEFAULT ''0'' COMMENT ''软删除：0 正常 / 1 已删'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_page.pg_data_source
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_page' AND table_name = 'pg_data_source');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_page`.`pg_data_source`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `code` varchar(50) NULL COMMENT ''数据源编码（软删唯一），页面与指标通过它引用'',
        MODIFY COLUMN `name` varchar(100) NOT NULL COMMENT ''数据源名'',
        MODIFY COLUMN `status` tinyint NULL DEFAULT ''1'' COMMENT ''状态：1 启用 / 0 停用'',
        MODIFY COLUMN `url` varchar(500) NULL COMMENT ''请求地址（source_type=api 时必填）'',
        MODIFY COLUMN `method` varchar(10) NULL COMMENT ''HTTP 方法：GET / POST'',
        MODIFY COLUMN `headers` JSON NULL COMMENT ''请求头（JSON 对象）'',
        MODIFY COLUMN `params` JSON NULL COMMENT ''查询参数（JSON 对象）'',
        MODIFY COLUMN `body` JSON NULL COMMENT ''请求体（JSON）'',
        MODIFY COLUMN `result` JSON NULL COMMENT ''响应样例（JSON），字段映射以它为参照'',
        MODIFY COLUMN `mock_data` JSON NULL COMMENT ''Mock 数据，接口未就绪时供编辑器预览'',
        MODIFY COLUMN `interceptors` JSON NULL COMMENT ''请求 / 响应拦截器配置（JSON）'',
        MODIFY COLUMN `deleted` tinyint NULL DEFAULT ''0'' COMMENT ''软删除：0 正常 / 1 已删'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_page.pg_dict
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_page' AND table_name = 'pg_dict');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_page`.`pg_dict`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `dict_type` varchar(50) NOT NULL COMMENT ''字典类型编码（软删唯一），页面通过 config.api.dictType 引用'',
        MODIFY COLUMN `dict_type_name` varchar(100) NULL COMMENT ''字典类型显示名'',
        MODIFY COLUMN `items` JSON NULL COMMENT ''字典项数组（JSON）：[{label, value}]'',
        MODIFY COLUMN `remark` varchar(255) NULL COMMENT ''备注'',
        MODIFY COLUMN `deleted` tinyint NULL DEFAULT ''0'' COMMENT ''软删除：0 正常 / 1 已删'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_page.pg_module
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_page' AND table_name = 'pg_module');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_page`.`pg_module`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `code` varchar(50) NOT NULL COMMENT ''模块编码，唯一（uk_code）'',
        MODIFY COLUMN `name` varchar(100) NOT NULL COMMENT ''模块名'',
        MODIFY COLUMN `description` varchar(255) NULL COMMENT ''模块说明'',
        MODIFY COLUMN `status` tinyint NULL DEFAULT ''1'' COMMENT ''状态：1 启用 / 0 停用'',
        MODIFY COLUMN `leader` varchar(50) NULL COMMENT ''模块负责人'',
        MODIFY COLUMN `icon` varchar(100) NULL COMMENT ''模块图标：图标名或 URL'',
        MODIFY COLUMN `envs` JSON NULL COMMENT ''该模块拥有的环境列表（JSON）'',
        MODIFY COLUMN `style_set_ids` JSON NULL COMMENT ''绑定的样式集 ID 数组（JSON）'',
        MODIFY COLUMN `default_dict_scopes` JSON NULL COMMENT ''默认字典作用域（JSON）'',
        MODIFY COLUMN `interceptors` JSON NULL COMMENT ''模块级拦截器配置（JSON）'',
        MODIFY COLUMN `deleted` tinyint NULL DEFAULT ''0'' COMMENT ''软删除：0 正常 / 1 已删'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_page.pg_module_data_source
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_page' AND table_name = 'pg_module_data_source');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_page`.`pg_module_data_source`
        MODIFY COLUMN `module_id` bigint NOT NULL COMMENT ''模块 ID（pg_module.id）'',
        MODIFY COLUMN `data_source_id` bigint NOT NULL COMMENT ''数据源 ID（pg_data_source.id）：模块的可用范围，AI 生成时只能引用这些''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_page.pg_module_dict
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_page' AND table_name = 'pg_module_dict');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_page`.`pg_module_dict`
        MODIFY COLUMN `module_id` bigint NOT NULL COMMENT ''模块 ID（pg_module.id）'',
        MODIFY COLUMN `dict_id` bigint NOT NULL COMMENT ''字典 ID（pg_dict.id）：模块的可用范围''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_page.pg_module_variable
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_page' AND table_name = 'pg_module_variable');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_page`.`pg_module_variable`
        MODIFY COLUMN `module_id` bigint NOT NULL COMMENT ''模块 ID（pg_module.id）'',
        MODIFY COLUMN `variable_id` bigint NOT NULL COMMENT ''变量 ID（pg_variable.id）：模块的可用范围''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_page.pg_page
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_page' AND table_name = 'pg_page');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_page`.`pg_page`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `name` varchar(100) NOT NULL COMMENT ''页面名'',
        MODIFY COLUMN `description` varchar(255) NULL COMMENT ''页面说明'',
        MODIFY COLUMN `version` int NULL DEFAULT ''0'' COMMENT ''当前版本号（对应 pg_page_version.version）；Schema 正文在 Mongo page_schemas'',
        MODIFY COLUMN `author` varchar(50) NULL COMMENT ''创建人用户名（写入时快照）'',
        MODIFY COLUMN `preview_img` varchar(500) NULL COMMENT ''预览图 URL'',
        MODIFY COLUMN `module_id` bigint NULL COMMENT ''所属模块 ID（pg_module.id），NULL = 未归属'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_page.pg_page_env
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_page' AND table_name = 'pg_page_env');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_page`.`pg_page_env`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `page_id` bigint NOT NULL COMMENT ''页面 ID（pg_page.id）'',
        MODIFY COLUMN `operator` varchar(50) NULL COMMENT ''部署人用户名（写入时快照）'',
        MODIFY COLUMN `deployed_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''部署到该环境的时间'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_page.pg_page_version
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_page' AND table_name = 'pg_page_version');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_page`.`pg_page_version`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `page_id` bigint NOT NULL COMMENT ''页面 ID（pg_page.id）'',
        MODIFY COLUMN `version` int NOT NULL COMMENT ''版本号，与 page_id 联合唯一（uk_page_version）'',
        MODIFY COLUMN `operator` varchar(50) NULL COMMENT ''操作人用户名（写入时快照）'',
        MODIFY COLUMN `remark` varchar(255) NULL COMMENT ''版本备注'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''创建时间（即该版本的生成时间）'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_page.pg_style_set
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_page' AND table_name = 'pg_style_set');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_page`.`pg_style_set`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `code` varchar(50) NOT NULL COMMENT ''样式集编码，唯一，页面 / 模块通过它引用'',
        MODIFY COLUMN `name` varchar(100) NOT NULL COMMENT ''样式集名'',
        MODIFY COLUMN `description` varchar(255) NULL COMMENT ''样式集说明'',
        MODIFY COLUMN `status` tinyint NULL DEFAULT ''1'' COMMENT ''状态：1 启用 / 0 停用'',
        MODIFY COLUMN `tokens` JSON NULL COMMENT ''设计令牌（JSON）：颜色 / 间距 / 字号'',
        MODIFY COLUMN `deleted` tinyint NULL DEFAULT ''0'' COMMENT ''软删除：0 正常 / 1 已删'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_page.pg_template
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_page' AND table_name = 'pg_template');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_page`.`pg_template`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `name` varchar(100) NOT NULL COMMENT ''模板名'',
        MODIFY COLUMN `description` varchar(255) NULL COMMENT ''模板说明'',
        MODIFY COLUMN `preview_img` varchar(500) NULL COMMENT ''预览图 URL'',
        MODIFY COLUMN `author` varchar(50) NULL COMMENT ''创建人用户名（写入时快照）'',
        MODIFY COLUMN `deleted` tinyint NULL DEFAULT ''0'' COMMENT ''软删除：0 正常 / 1 已删'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_page.pg_variable
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_page' AND table_name = 'pg_variable');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_page`.`pg_variable`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `code` varchar(50) NULL COMMENT ''变量编码（软删唯一），页面通过 {{ vars.code }} 引用'',
        MODIFY COLUMN `name` varchar(100) NOT NULL COMMENT ''变量名'',
        MODIFY COLUMN `value` JSON NULL COMMENT ''默认值（JSON，类型由 value_type 决定）'',
        MODIFY COLUMN `description` varchar(255) NULL COMMENT ''变量说明'',
        MODIFY COLUMN `status` tinyint NULL DEFAULT ''1'' COMMENT ''状态：1 启用 / 0 停用'',
        MODIFY COLUMN `deleted` tinyint NULL DEFAULT ''0'' COMMENT ''软删除：0 正常 / 1 已删'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_system.stat_visit
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_system' AND table_name = 'stat_visit');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_system`.`stat_visit`
        MODIFY COLUMN `date` date NOT NULL COMMENT ''统计日期（主键，一天一行，重复写靠 ON DUPLICATE KEY 累加）'',
        MODIFY COLUMN `visits` int NULL DEFAULT ''0'' COMMENT ''当日访问次数'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''最后一次累加时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_system.sys_log
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_system' AND table_name = 'sys_log');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_system`.`sys_log`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `operator` varchar(50) NULL COMMENT ''操作人用户名（写入时快照，用户改名不影响历史）'',
        MODIFY COLUMN `action` varchar(50) NULL COMMENT ''动作码，如 user.create / page.publish'',
        MODIFY COLUMN `action_label` varchar(100) NULL COMMENT ''动作中文名，供列表直接展示'',
        MODIFY COLUMN `target_type` varchar(50) NULL COMMENT ''操作对象类型：user / role / menu / page / document …'',
        MODIFY COLUMN `target_id` varchar(64) NULL COMMENT ''操作对象 ID（字符串，兼容非数字主键）'',
        MODIFY COLUMN `detail` varchar(500) NULL COMMENT ''变更摘要（不放敏感字段）'',
        MODIFY COLUMN `ip` varchar(50) NULL COMMENT ''来源 IP'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''发生时间'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间（日志实际不改，保留通用列）''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_system.sys_menu
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_system' AND table_name = 'sys_menu');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_system`.`sys_menu`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `label` varchar(50) NOT NULL COMMENT ''显示名（菜单名 / 按钮名）'',
        MODIFY COLUMN `icon` varchar(100) NULL COMMENT ''菜单图标：图标名或 URL'',
        MODIFY COLUMN `path` varchar(200) NULL COMMENT ''前端路由路径（type=button 时为 NULL）'',
        MODIFY COLUMN `sort` int NULL DEFAULT ''0'' COMMENT ''同级排序，越小越靠前'',
        MODIFY COLUMN `visible` tinyint NULL DEFAULT ''1'' COMMENT ''是否显示：1 显示 / 0 隐藏'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_system.sys_role
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_system' AND table_name = 'sys_role');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_system`.`sys_role`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `code` varchar(50) NOT NULL COMMENT ''角色编码，唯一（uk_code），权限判定用它'',
        MODIFY COLUMN `name` varchar(50) NOT NULL COMMENT ''角色名'',
        MODIFY COLUMN `description` varchar(255) NULL COMMENT ''角色说明'',
        MODIFY COLUMN `deleted` tinyint NULL DEFAULT ''0'' COMMENT ''软删除：0 正常 / 1 已删'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_system.sys_role_menu
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_system' AND table_name = 'sys_role_menu');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_system`.`sys_role_menu`
        MODIFY COLUMN `role_id` bigint NOT NULL COMMENT ''角色 ID（sys_role.id）'',
        MODIFY COLUMN `menu_id` bigint NOT NULL COMMENT ''菜单 / 权限 ID（sys_menu.id）''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_system.sys_settings
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_system' AND table_name = 'sys_settings');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_system`.`sys_settings`
        MODIFY COLUMN `id` tinyint NOT NULL DEFAULT ''1'' COMMENT ''主键，恒为 1（单行表）'',
        MODIFY COLUMN `site_name` varchar(100) NULL COMMENT ''站点名称'',
        MODIFY COLUMN `logo` varchar(500) NULL COMMENT ''站点 Logo URL'',
        MODIFY COLUMN `footer` varchar(500) NULL COMMENT ''页脚文案'',
        MODIFY COLUMN `enable_register` tinyint NULL DEFAULT ''0'' COMMENT ''是否允许自助注册：1 允许 / 0 关闭'',
        MODIFY COLUMN `enable_review` tinyint NULL DEFAULT ''0'' COMMENT ''新注册用户是否需要审核：1 需要 / 0 直接启用'',
        MODIFY COLUMN `theme` varchar(20) NULL COMMENT ''默认主题'',
        MODIFY COLUMN `language` varchar(20) NULL COMMENT ''默认语言（如 zh-CN）'',
        MODIFY COLUMN `icp` varchar(100) NULL COMMENT ''ICP 备案号'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间（单行表，无 created_at）''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_system.sys_user
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_system' AND table_name = 'sys_user');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_system`.`sys_user`
        MODIFY COLUMN `id` bigint NOT NULL COMMENT ''主键（雪花 ID，应用侧生成）'',
        MODIFY COLUMN `username` varchar(50) NOT NULL COMMENT ''登录名，唯一（uk_username）'',
        MODIFY COLUMN `password` varchar(100) NOT NULL COMMENT ''密码哈希（BCrypt，不可逆）'',
        MODIFY COLUMN `nickname` varchar(50) NOT NULL COMMENT ''显示名'',
        MODIFY COLUMN `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- free_system.sys_user_role
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_system' AND table_name = 'sys_user_role');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_system`.`sys_user_role`
        MODIFY COLUMN `user_id` bigint NOT NULL COMMENT ''用户 ID（sys_user.id）'',
        MODIFY COLUMN `role_id` bigint NOT NULL COMMENT ''角色 ID（sys_role.id）''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
