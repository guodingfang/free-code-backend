-- =====================================================
-- V24: 修复并补全表 / 字段注释（幂等，可安全重复执行）
--
-- 修两件真实缺陷：
--   1) 二次编码乱码 —— 存的是「UTF-8 字节被当作 CP1252 解码后又存成 UTF-8」的文本，
--      表表现如 `é¡µé¢çŽ¯å¢ƒ...`。涉及 pg_page_env 的表注释、以及
--      rq_metric_suggestion / rq_component_capability.contract /
--      rq_document.source_ref|source_version / pg_component.icon /
--      rq_doc_metric_link.confidence 的注释。
--      根因是历史执行方式（PS 5.1 按 GBK 读 UTF-8 文件再管道给 mysql），
--      **不是 DDL 写错** —— V4 / V8 里的中文本身是对的。
--   2) 整表无注释 —— V13(pg_page_acl) / V15(rq_document_acl) / V17(rq_task)
--      建表时没写 COMMENT，客户端里既没有表备注也没有字段备注。
--      这三处已同步补进各自的 DDL，全新数据卷不再需要本脚本。
--
-- ⚠️ 排序：本文件字典序排在 V4 / V8 / V1__* 之前。全新数据卷执行到本脚本时
--    pg_page_env / pg_component / rq_document 等表还没建出来，直接 ALTER 会报错
--    （mysql 批处理默认遇错即停，后面的语句全部不执行）。
--    因此每张表都先查 information_schema，不存在就 `DO 0` 跳过 —— 与 V12 同一写法。
--
-- 执行方式必须保证字节原样传入，否则会再次写出乱码：
--   cmd /c "docker exec -i free-mysql mysql -uroot -proot < sql\V24__fix_table_comments.sql"
-- 不要用 PowerShell 的 `Get-Content -Raw | docker exec -i mysql`。
--
-- MODIFY COLUMN 用的是当前实际定义（类型 / 可空 / 默认值原样保留），只改 COMMENT；
-- 已用「改前 mysqldump vs 改后 information_schema」逐列比对验证 69 列无实质变化。
-- =====================================================

SET NAMES utf8mb4;

-- -----------------------------------------------------
-- 1. free_page.pg_page_env —— 表注释乱码 + 3 个字段注释乱码
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_page' AND table_name = 'pg_page_env');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_page`.`pg_page_env`
        COMMENT = ''页面环境部署指针（page + env → version）：同一快照可被多环境指向，切环境只改指针'',
        MODIFY COLUMN `env` VARCHAR(20) NOT NULL COMMENT ''环境：test / pre / prod'',
        MODIFY COLUMN `version` INT NOT NULL COMMENT ''当前指向的版本号'',
        MODIFY COLUMN `schema_ref` VARCHAR(100) DEFAULT NULL COMMENT ''MongoDB 快照 _id（冗余自 pg_page_version）''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- 2. free_page.pg_component.icon —— 字段注释乱码
--    ⚠️ 表在 V1 就有，但 `icon` 列是 V7 才 ADD COLUMN，而 V7 排在本脚本之后。
--    只判表存在会在全新数据卷上报 ERROR 1054 Unknown column 'icon'（实测复现），
--    所以这里还要判列存在。
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_page' AND table_name = 'pg_component');
SET @col_exists := (SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = 'free_page' AND table_name = 'pg_component' AND column_name = 'icon');
SET @sql := IF(@tbl_exists > 0 AND @col_exists > 0,
    'ALTER TABLE `free_page`.`pg_component`
        MODIFY COLUMN `icon` VARCHAR(255) DEFAULT NULL
            COMMENT ''组件图标：图标名或 URL，供编辑器组件面板展示''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- 3. free_page.pg_page_acl —— 表注释与全部字段注释都缺失
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_page' AND table_name = 'pg_page_acl');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_page`.`pg_page_acl`
        COMMENT = ''页面访问控制（ACL）：按用户/角色授予 view / edit / publish / delete'',
        MODIFY COLUMN `id` BIGINT NOT NULL COMMENT ''主键（雪花 ID）'',
        MODIFY COLUMN `page_id` BIGINT NOT NULL COMMENT ''页面 ID（pg_page.id）'',
        MODIFY COLUMN `subject_type` VARCHAR(16) NOT NULL COMMENT ''授权主体类型：user / role'',
        MODIFY COLUMN `subject_id` BIGINT NOT NULL COMMENT ''授权主体 ID（用户 ID 或角色 ID）'',
        MODIFY COLUMN `permission` VARCHAR(16) NOT NULL COMMENT ''权限：view / edit / publish / delete'',
        MODIFY COLUMN `created_by` VARCHAR(64) DEFAULT NULL COMMENT ''创建人'',
        MODIFY COLUMN `created_at` DATETIME DEFAULT NULL COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` DATETIME DEFAULT NULL COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- 4. free_knowledge.rq_document_acl —— 表注释与全部字段注释都缺失
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_document_acl');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_knowledge`.`rq_document_acl`
        COMMENT = ''文档访问控制（ACL）：按用户/角色授予 view / edit'',
        MODIFY COLUMN `id` BIGINT NOT NULL COMMENT ''主键（雪花 ID）'',
        MODIFY COLUMN `document_id` BIGINT NOT NULL COMMENT ''文档 ID（rq_document.id）'',
        MODIFY COLUMN `subject_type` VARCHAR(16) NOT NULL COMMENT ''授权主体类型：user / role'',
        MODIFY COLUMN `subject_id` BIGINT NOT NULL COMMENT ''授权主体 ID（用户 ID 或角色 ID）'',
        MODIFY COLUMN `permission` VARCHAR(16) NOT NULL COMMENT ''权限：view / edit'',
        MODIFY COLUMN `created_by` VARCHAR(64) DEFAULT NULL COMMENT ''创建人'',
        MODIFY COLUMN `created_at` DATETIME DEFAULT NULL COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` DATETIME DEFAULT NULL COMMENT ''更新时间''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- 5. free_knowledge.rq_task —— 表注释与全部字段注释都缺失
--    progress / stage / cancel_requested 由 V18 追加，注释在这里补
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_task');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_knowledge`.`rq_task`
        COMMENT = ''异步任务队列：导入/重建/向量化/OCR 等后台任务，靠租约与幂等键多实例安全消费'',
        MODIFY COLUMN `id` BIGINT NOT NULL COMMENT ''主键（雪花 ID）'',
        MODIFY COLUMN `task_type` VARCHAR(64) NOT NULL
            COMMENT ''任务类型：document_ocr / document_reindex / embedding_rebuild / page_index_rebuild'',
        MODIFY COLUMN `biz_id` BIGINT DEFAULT NULL COMMENT ''业务对象 ID（文档 / 页面等，随 task_type 而定）'',
        MODIFY COLUMN `module_id` BIGINT DEFAULT NULL COMMENT ''模块 ID（可选，用于按模块限流/过滤）'',
        MODIFY COLUMN `payload_json` LONGTEXT DEFAULT NULL COMMENT ''任务参数（JSON，运行时原样传给 handler）'',
        MODIFY COLUMN `status` VARCHAR(20) NOT NULL DEFAULT ''queued''
            COMMENT ''状态：queued 排队 / running 执行中 / succeeded 成功 / failed 失败 / cancelled 已取消'',
        MODIFY COLUMN `priority` INT NOT NULL DEFAULT 0 COMMENT ''优先级：越大越先被领取'',
        MODIFY COLUMN `attempts` INT NOT NULL DEFAULT 0 COMMENT ''已尝试次数'',
        MODIFY COLUMN `max_attempts` INT NOT NULL DEFAULT 3 COMMENT ''最大尝试次数，超过置 failed'',
        MODIFY COLUMN `next_run_at` DATETIME NOT NULL COMMENT ''最早可执行时间（失败重试时后移）'',
        MODIFY COLUMN `lease_owner` VARCHAR(64) DEFAULT NULL COMMENT ''租约持有者（runner 实例标识）'',
        MODIFY COLUMN `lease_until` DATETIME DEFAULT NULL
            COMMENT ''租约到期时间：过期后可被其他实例接管，避免 runner 崩溃后任务永久卡住'',
        MODIFY COLUMN `last_error` VARCHAR(500) DEFAULT NULL COMMENT ''最近一次失败原因'',
        MODIFY COLUMN `idempotency_key` VARCHAR(128) NOT NULL
            COMMENT ''幂等键（task_type + biz_id + payload 摘要）：重复入队返回已有任务而不是新建'',
        MODIFY COLUMN `created_by` BIGINT DEFAULT NULL COMMENT ''创建人用户 ID'',
        MODIFY COLUMN `operator` VARCHAR(64) DEFAULT NULL COMMENT ''创建人用户名或 auto（定时任务）'',
        MODIFY COLUMN `created_at` DATETIME DEFAULT NULL COMMENT ''创建时间'',
        MODIFY COLUMN `updated_at` DATETIME DEFAULT NULL COMMENT ''更新时间'',
        MODIFY COLUMN `finished_at` DATETIME DEFAULT NULL COMMENT ''终态时间（成功/失败/取消）'',
        MODIFY COLUMN `progress` INT NOT NULL DEFAULT 0 COMMENT ''进度百分比 0–100（逐条上报，不是心跳）'',
        MODIFY COLUMN `stage` VARCHAR(64) DEFAULT NULL COMMENT ''当前阶段描述（如「识别第 3/8 页」）'',
        MODIFY COLUMN `cancel_requested` TINYINT NOT NULL DEFAULT 0
            COMMENT ''取消标记：1 表示请求取消，handler 在检查点自行退出''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- 6. free_knowledge.rq_metric_suggestion —— 表注释及 11 个字段注释乱码
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_metric_suggestion');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_knowledge`.`rq_metric_suggestion`
        COMMENT = ''待建指标候选：从文档切块中自动识别、待人工确认入库的指标'',
        MODIFY COLUMN `chunk_id` BIGINT DEFAULT NULL COMMENT ''证据切块 rq_chunk.id'',
        MODIFY COLUMN `name` VARCHAR(200) NOT NULL COMMENT ''候选指标名（原文）'',
        MODIFY COLUMN `normalized_name` VARCHAR(200) NOT NULL COMMENT ''归一化名称，用于去重'',
        MODIFY COLUMN `unit_hint` VARCHAR(32) DEFAULT NULL COMMENT ''根据后缀猜测的单位'',
        MODIFY COLUMN `definition_snippet` TEXT COMMENT ''证据上下文（≤500 字）'',
        MODIFY COLUMN `confidence` DECIMAL(5,4) DEFAULT NULL COMMENT ''识别置信度 0–1'',
        MODIFY COLUMN `frequency` INT NOT NULL DEFAULT 1 COMMENT ''同一文档内出现次数'',
        MODIFY COLUMN `status` VARCHAR(20) NOT NULL DEFAULT ''pending''
            COMMENT ''pending 待建 / created 已建 / ignored 已忽略'',
        MODIFY COLUMN `metric_id` BIGINT DEFAULT NULL COMMENT ''created 后指向 rq_metric.id'',
        MODIFY COLUMN `source` VARCHAR(20) NOT NULL DEFAULT ''auto'' COMMENT ''来源：auto 自动识别 / manual 人工'',
        MODIFY COLUMN `deleted` TINYINT NOT NULL DEFAULT 0 COMMENT ''软删除：0 正常 / 1 已删''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- 7. free_knowledge.rq_component_capability.contract —— 字段注释乱码
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_component_capability');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_knowledge`.`rq_component_capability`
        MODIFY COLUMN `contract` JSON DEFAULT NULL
            COMMENT ''机器可读契约（由组件描述符派生）: {props,events,slots,binding,styleDefaults,examples}''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- 8. free_knowledge.rq_doc_metric_link.confidence —— 字段注释乱码
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_doc_metric_link');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_knowledge`.`rq_doc_metric_link`
        MODIFY COLUMN `confidence` DECIMAL(5,4) DEFAULT NULL COMMENT ''自动匹配置信度 0–1''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- 9. free_knowledge.rq_document.source_ref / source_version / source_type
--    source_ref / source_version 是乱码；source_type 是**旧版本文案**：
--    现有库停在「manual / api / upload」，V8 加入 Confluence 后已变成
--    「manual / api / upload / confluence」但没同步到已有数据卷。
--    （全新数据卷与已有数据卷逐条比对时发现，属于注释漂移而非乱码。）
-- -----------------------------------------------------
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = 'free_knowledge' AND table_name = 'rq_document');
SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `free_knowledge`.`rq_document`
        MODIFY COLUMN `source_type` VARCHAR(20) NOT NULL DEFAULT ''manual''
            COMMENT ''manual 粘贴导入 / api 接口写入 / upload 文件上传 / confluence 页面同步'',
        MODIFY COLUMN `source_ref` VARCHAR(255) DEFAULT NULL
            COMMENT ''来源定位：upload=原始文件名 / confluence=pageId'',
        MODIFY COLUMN `source_version` VARCHAR(64) DEFAULT NULL
            COMMENT ''来源版本：confluence=页面版本号 / upload=文件 sha256 前 16 位''',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
