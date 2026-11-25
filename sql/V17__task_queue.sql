-- V17: knowledge task queue（异步队列，与 rq_job 执行日志是两件事）
-- 注释已在此写全：已有数据卷由 V24__fix_table_comments.sql 补齐
-- （本文件用 IF NOT EXISTS，对已存在的表不会生效）。
--
-- ⚠️ 必须自带库上下文：本文件字典序排在 V8__init_knowledge.sql 之前，
--    docker-entrypoint 执行时没有默认库（早期版本报 ERROR 1046 No database selected）。
-- 容器内 mysql 客户端默认 character_set_client=latin1，不加这行中文注释会被双重编码成乱码
SET NAMES utf8mb4;

CREATE DATABASE IF NOT EXISTS `free_knowledge`
    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE `free_knowledge`;

CREATE TABLE IF NOT EXISTS `rq_task` (
  `id` BIGINT NOT NULL COMMENT '主键（雪花 ID）',
  `task_type` VARCHAR(64) NOT NULL
      COMMENT '任务类型：document_ocr / document_reindex / embedding_rebuild / page_index_rebuild',
  `biz_id` BIGINT DEFAULT NULL COMMENT '业务对象 ID（文档 / 页面等，随 task_type 而定）',
  `module_id` BIGINT DEFAULT NULL COMMENT '模块 ID（可选，用于按模块限流/过滤）',
  `payload_json` LONGTEXT DEFAULT NULL COMMENT '任务参数（JSON，运行时原样传给 handler）',
  `status` VARCHAR(20) NOT NULL DEFAULT 'queued'
      COMMENT '状态：queued 排队 / running 执行中 / succeeded 成功 / failed 失败 / cancelled 已取消',
  `priority` INT NOT NULL DEFAULT 0 COMMENT '优先级：越大越先被领取',
  `attempts` INT NOT NULL DEFAULT 0 COMMENT '已尝试次数',
  `max_attempts` INT NOT NULL DEFAULT 3 COMMENT '最大尝试次数，超过置 failed',
  `next_run_at` DATETIME NOT NULL COMMENT '最早可执行时间（失败重试时后移）',
  `lease_owner` VARCHAR(64) DEFAULT NULL COMMENT '租约持有者（runner 实例标识）',
  `lease_until` DATETIME DEFAULT NULL
      COMMENT '租约到期时间：过期后可被其他实例接管，避免 runner 崩溃后任务永久卡住',
  `last_error` VARCHAR(500) DEFAULT NULL COMMENT '最近一次失败原因',
  `idempotency_key` VARCHAR(128) NOT NULL
      COMMENT '幂等键（task_type + biz_id + payload 摘要）：重复入队返回已有任务而不是新建',
  `created_by` BIGINT DEFAULT NULL COMMENT '创建人用户 ID',
  `operator` VARCHAR(64) DEFAULT NULL COMMENT '创建人用户名或 auto（定时任务）',
  `created_at` DATETIME DEFAULT NULL COMMENT '创建时间',
  `updated_at` DATETIME DEFAULT NULL COMMENT '更新时间',
  `finished_at` DATETIME DEFAULT NULL COMMENT '终态时间（成功/失败/取消）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_rq_task_idempotency` (`idempotency_key`),
  KEY `idx_rq_task_claim` (`status`, `next_run_at`, `priority`),
  KEY `idx_rq_task_biz` (`task_type`, `biz_id`),
  KEY `idx_rq_task_lease` (`status`, `lease_until`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  COMMENT='异步任务队列：导入/重建/向量化/OCR 等后台任务，靠租约与幂等键多实例安全消费';
