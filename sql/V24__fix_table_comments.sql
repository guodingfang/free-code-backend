-- =====================================================
-- V24: 修复并补全表/字段注释（幂等）
--
-- 背景：两处真实缺陷
--   1) 二次编码乱码 —— `pg_page_env` 的注释、以及 `rq_metric_suggestion`、
--      `rq_component_capability.contract`、`rq_document.source_ref/source_version`、
--      `pg_component.icon`、`rq_doc_metric_link.confidence` 等字段注释，
--      存的是「UTF-8 字节被当作 CP1252 解码后又存成 UTF-8」的乱码
--      （表表现：`é¡µé¢çŽ¯å¢ƒ...`）。它们是历史执行方式造成的，不是 DDL 写错 ——
--      V4 / V8 里的中文本身是对的，只有已存在的库被污染了。
--   2) 整表无注释 —— V13(pg_page_acl) / V15(rq_document_acl) / V17(rq_task)
--      建表时没写 COMMENT，于是这些表在客户端里既没有表备注、也没有字段备注。
--
-- 为什么单独一个脚本：修的是**already-existing 数据卷**。全新数据卷由
-- V13 / V15 / V17 / V4 / V8 的 DDL 直接建对（本次同时补上了那三份 DDL 的 COMMENT），
-- 不需要也不会重复执行本脚本的效果。
--
-- ⚠️ 执行方式必须能保证字节原样传入，否则会再次写出乱码：
--      cmd /c "docker exec -i free-mysql mysql -uroot -proot < sql\V24__fix_table_comments.sql"
--    不要用 PowerShell 的 `Get-Content -Raw | docker exec -i mysql`
--    （PS 5.1 按 GBK 读 UTF-8 文件，正是本次乱码的来源）。
--    脚本内已 SET NAMES utf8mb4，并对每张表显式带库名（docker exec 传入时没有默认库）。
--
-- 幂等：ALTER TABLE ... COMMENT 重复设置同值是 no-op；
--       MODIFY COLUMN 用的是当前实际定义（类型/可空/默认值原样保留），只改 COMMENT。
--
-- ⚠️ 验证「只改了注释、没动类型」时的一个假阳性坑：
--    用 information_schema.COLUMNS 的 EXTRA 去比对 mysqldump 会看起来每列都变了 ——
--    EXTRA 里的 DEFAULT_GENERATED 是 information_schema 对「默认值由表达式生成」的列
--    的固定标注，任何 DEFAULT CURRENT_TIMESTAMP 列都有，而 mysqldump 不输出它。
--    证据：从未被本脚本触碰的 pg_page.created_at 同样带它。
--    比对时要把 DEFAULT_GENERATED 从 EXTRA 里剔除，否则会误判成「改了可空性」。
-- =====================================================

SET NAMES utf8mb4;

-- -----------------------------------------------------
-- 一、表注释
-- -----------------------------------------------------

-- 修复：二次编码乱码
ALTER TABLE `free_page`.`pg_page_env`
    COMMENT = '页面环境部署指针（page + env → version）：同一快照可被多环境指向，切环境只改指针';

-- 修复：二次编码乱码
ALTER TABLE `free_knowledge`.`rq_metric_suggestion`
    COMMENT = '待建指标候选：从文档切块中自动识别、待人工确认入库的指标';

-- 补齐：建表时无注释
ALTER TABLE `free_page`.`pg_page_acl`
    COMMENT = '页面访问控制（ACL）：按用户/角色授予 view / edit / publish / delete';

ALTER TABLE `free_knowledge`.`rq_document_acl`
    COMMENT = '文档访问控制（ACL）：按用户/角色授予 view / edit';

ALTER TABLE `free_knowledge`.`rq_task`
    COMMENT = '异步任务队列：导入/重建/向量化/OCR 等后台任务，靠租约与幂等键多实例安全消费';

-- -----------------------------------------------------
-- 二、字段注释：修复二次编码乱码
--     MODIFY 必须带完整定义，这里按当前实际定义原样保留，只追加 COMMENT
-- -----------------------------------------------------

ALTER TABLE `free_page`.`pg_page_env`
    MODIFY COLUMN `env` VARCHAR(20) NOT NULL COMMENT '环境：test / pre / prod',
    MODIFY COLUMN `version` INT NOT NULL COMMENT '当前指向的版本号',
    MODIFY COLUMN `schema_ref` VARCHAR(100) DEFAULT NULL COMMENT 'MongoDB 快照 _id（冗余自 pg_page_version）';

ALTER TABLE `free_page`.`pg_component`
    MODIFY COLUMN `icon` VARCHAR(255) DEFAULT NULL COMMENT '组件图标：图标名或 URL，供编辑器组件面板展示';

ALTER TABLE `free_knowledge`.`rq_component_capability`
    MODIFY COLUMN `contract` JSON DEFAULT NULL
        COMMENT '机器可读契约（由组件描述符派生）: {props,events,slots,binding,styleDefaults,examples}';

ALTER TABLE `free_knowledge`.`rq_doc_metric_link`
    MODIFY COLUMN `confidence` DECIMAL(5,4) DEFAULT NULL COMMENT '自动匹配置信度 0–1';

ALTER TABLE `free_knowledge`.`rq_document`
    MODIFY COLUMN `source_ref` VARCHAR(255) DEFAULT NULL
        COMMENT '来源定位：upload=原始文件名 / confluence=pageId',
    MODIFY COLUMN `source_version` VARCHAR(64) DEFAULT NULL
        COMMENT '来源版本：confluence=页面版本号 / upload=文件 sha256 前 16 位';

ALTER TABLE `free_knowledge`.`rq_metric_suggestion`
    MODIFY COLUMN `chunk_id` BIGINT DEFAULT NULL COMMENT '证据切块 rq_chunk.id',
    MODIFY COLUMN `name` VARCHAR(200) NOT NULL COMMENT '候选指标名（原文）',
    MODIFY COLUMN `normalized_name` VARCHAR(200) NOT NULL COMMENT '归一化名称，用于去重',
    MODIFY COLUMN `unit_hint` VARCHAR(32) DEFAULT NULL COMMENT '根据后缀猜测的单位',
    MODIFY COLUMN `definition_snippet` TEXT COMMENT '证据上下文（≤500 字）',
    MODIFY COLUMN `confidence` DECIMAL(5,4) DEFAULT NULL COMMENT '识别置信度 0–1',
    MODIFY COLUMN `frequency` INT NOT NULL DEFAULT 1 COMMENT '同一文档内出现次数',
    MODIFY COLUMN `status` VARCHAR(20) NOT NULL DEFAULT 'pending'
        COMMENT 'pending 待建 / created 已建 / ignored 已忽略',
    MODIFY COLUMN `metric_id` BIGINT DEFAULT NULL COMMENT 'created 后指向 rq_metric.id',
    MODIFY COLUMN `source` VARCHAR(20) NOT NULL DEFAULT 'auto' COMMENT '来源：auto 自动识别 / manual 人工',
    MODIFY COLUMN `deleted` TINYINT NOT NULL DEFAULT 0 COMMENT '软删除：0 正常 / 1 已删';

-- -----------------------------------------------------
-- 三、字段注释：补齐建表时完全没写的三张表
-- -----------------------------------------------------

ALTER TABLE `free_page`.`pg_page_acl`
    MODIFY COLUMN `id` BIGINT NOT NULL COMMENT '主键（雪花 ID）',
    MODIFY COLUMN `page_id` BIGINT NOT NULL COMMENT '页面 ID（pg_page.id）',
    MODIFY COLUMN `subject_type` VARCHAR(16) NOT NULL COMMENT '授权主体类型：user / role',
    MODIFY COLUMN `subject_id` BIGINT NOT NULL COMMENT '授权主体 ID（用户 ID 或角色 ID）',
    MODIFY COLUMN `permission` VARCHAR(16) NOT NULL COMMENT '权限：view / edit / publish / delete',
    MODIFY COLUMN `created_by` VARCHAR(64) DEFAULT NULL COMMENT '创建人',
    MODIFY COLUMN `created_at` DATETIME DEFAULT NULL COMMENT '创建时间',
    MODIFY COLUMN `updated_at` DATETIME DEFAULT NULL COMMENT '更新时间';

ALTER TABLE `free_knowledge`.`rq_document_acl`
    MODIFY COLUMN `id` BIGINT NOT NULL COMMENT '主键（雪花 ID）',
    MODIFY COLUMN `document_id` BIGINT NOT NULL COMMENT '文档 ID（rq_document.id）',
    MODIFY COLUMN `subject_type` VARCHAR(16) NOT NULL COMMENT '授权主体类型：user / role',
    MODIFY COLUMN `subject_id` BIGINT NOT NULL COMMENT '授权主体 ID（用户 ID 或角色 ID）',
    MODIFY COLUMN `permission` VARCHAR(16) NOT NULL COMMENT '权限：view / edit',
    MODIFY COLUMN `created_by` VARCHAR(64) DEFAULT NULL COMMENT '创建人',
    MODIFY COLUMN `created_at` DATETIME DEFAULT NULL COMMENT '创建时间',
    MODIFY COLUMN `updated_at` DATETIME DEFAULT NULL COMMENT '更新时间';

ALTER TABLE `free_knowledge`.`rq_task`
    MODIFY COLUMN `id` BIGINT NOT NULL COMMENT '主键（雪花 ID）',
    MODIFY COLUMN `task_type` VARCHAR(64) NOT NULL
        COMMENT '任务类型：document_ocr / document_reindex / embedding_rebuild / page_index_rebuild',
    MODIFY COLUMN `biz_id` BIGINT DEFAULT NULL COMMENT '业务对象 ID（文档 / 页面等，随 task_type 而定）',
    MODIFY COLUMN `module_id` BIGINT DEFAULT NULL COMMENT '模块 ID（可选，用于按模块限流/过滤）',
    MODIFY COLUMN `payload_json` LONGTEXT DEFAULT NULL COMMENT '任务参数（JSON，运行时原样传给 handler）',
    MODIFY COLUMN `status` VARCHAR(20) NOT NULL DEFAULT 'queued'
        COMMENT '状态：queued 排队 / running 执行中 / succeeded 成功 / failed 失败 / cancelled 已取消',
    MODIFY COLUMN `priority` INT NOT NULL DEFAULT 0 COMMENT '优先级：越大越先被领取',
    MODIFY COLUMN `attempts` INT NOT NULL DEFAULT 0 COMMENT '已尝试次数',
    MODIFY COLUMN `max_attempts` INT NOT NULL DEFAULT 3 COMMENT '最大尝试次数，超过置 failed',
    MODIFY COLUMN `next_run_at` DATETIME NOT NULL COMMENT '最早可执行时间（失败重试时后移）',
    MODIFY COLUMN `lease_owner` VARCHAR(64) DEFAULT NULL COMMENT '租约持有者（runner 实例标识）',
    MODIFY COLUMN `lease_until` DATETIME DEFAULT NULL
        COMMENT '租约到期时间：过期后可被其他实例接管，避免 runner 崩溃后任务永久卡住',
    MODIFY COLUMN `last_error` VARCHAR(500) DEFAULT NULL COMMENT '最近一次失败原因',
    MODIFY COLUMN `idempotency_key` VARCHAR(128) NOT NULL
        COMMENT '幂等键（task_type + biz_id + payload 摘要）：重复入队返回已有任务而不是新建',
    MODIFY COLUMN `created_by` BIGINT DEFAULT NULL COMMENT '创建人用户 ID',
    MODIFY COLUMN `operator` VARCHAR(64) DEFAULT NULL COMMENT '创建人用户名或 auto（定时任务）',
    MODIFY COLUMN `created_at` DATETIME DEFAULT NULL COMMENT '创建时间',
    MODIFY COLUMN `updated_at` DATETIME DEFAULT NULL COMMENT '更新时间',
    MODIFY COLUMN `finished_at` DATETIME DEFAULT NULL COMMENT '终态时间（成功/失败/取消）',
    MODIFY COLUMN `progress` INT NOT NULL DEFAULT 0 COMMENT '进度百分比 0–100（逐条上报，不是心跳）',
    MODIFY COLUMN `stage` VARCHAR(64) DEFAULT NULL COMMENT '当前阶段描述（如「识别第 3/8 页」）',
    MODIFY COLUMN `cancel_requested` TINYINT NOT NULL DEFAULT 0
        COMMENT '取消标记：1 表示请求取消，handler 在检查点自行退出';
