-- =====================================================
-- V26: 页面按「模块 + 路径」访问（幂等）
--
-- 背景：低代码页面原来只能按 pageId 访问，原手写项目是
--   /<模块>/<路径>。本脚本补齐两列 + 唯一约束：
--   pg_page.path       —— 原文，保留大小写，用于展示 / 生成链接
--   pg_page.path_norm  —— 规范化值，唯一索引与查询都走它
--   pg_page.path_key   —— 生成列，唯一索引载体（MySQL 没有部分索引）
--   pg_module.slug     —— 模块的 URL 段（kebab），如 new-energy-shaanxi
--
-- 为什么唯一键是生成列而不是 (module_id, path_norm)：
--   1) MySQL 没有 partial index，无法写 WHERE deleted = 0；
--   2) NULL 不参与唯一判定，(NULL,'home') 可以重复出现，
--      绕过校验的写入会漏网。
--   生成列把「已删除 / 无路径」折叠成 NULL，其余折叠成
--   "<module_id 或 0>:<path_norm>"，一条普通唯一索引就同时满足了
--   「模块内唯一」「软删即释放」「未归属也不塌陷」。
--
-- 可重复执行。
-- =====================================================

USE `free_page`;

-- 容器内 mysql 客户端默认 character_set_client=latin1，不加这行中文注释会被双重编码成乱码
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS `add_page_path_module_slug`;
DELIMITER $$
CREATE PROCEDURE `add_page_path_module_slug`()
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE()
          AND TABLE_NAME = 'pg_page'
          AND COLUMN_NAME = 'path'
    ) THEN
        ALTER TABLE `pg_page`
            ADD COLUMN `path` VARCHAR(255) DEFAULT NULL
                COMMENT '访问路径原文（保留大小写，仅用于展示 / 生成链接）' AFTER `module_id`,
            ADD COLUMN `path_norm` VARCHAR(255) DEFAULT NULL
                COMMENT '规范化路径（小写、去首尾斜杠、合并连续斜杠），唯一索引与匹配都走它' AFTER `path`,
            ADD COLUMN `path_key` VARCHAR(300)
                GENERATED ALWAYS AS (
                    CASE
                        WHEN `deleted` = 0 AND `path_norm` IS NOT NULL AND `path_norm` <> ''
                            THEN CONCAT(COALESCE(`module_id`, 0), ':', `path_norm`)
                        ELSE NULL
                    END
                ) STORED
                COMMENT '唯一键载体：模块 + 规范化路径；NULL 不参与唯一判定' AFTER `path_norm`,
            ADD UNIQUE KEY `uk_page_module_path` (`path_key`);
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE()
          AND TABLE_NAME = 'pg_module'
          AND COLUMN_NAME = 'slug'
    ) THEN
        ALTER TABLE `pg_module`
            ADD COLUMN `slug` VARCHAR(120) DEFAULT NULL
                COMMENT 'URL 段（kebab），页面地址 /<slug>/<path>' AFTER `code`,
            ADD UNIQUE KEY `uk_module_slug` (`slug`);
    END IF;

    -- 按路径反查 / 列表按路径筛选都只带 path_norm，组合唯一索引帮不上忙，单独补一条
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.STATISTICS
        WHERE TABLE_SCHEMA = DATABASE()
          AND TABLE_NAME = 'pg_page'
          AND INDEX_NAME = 'idx_page_path_norm'
    ) THEN
        ALTER TABLE `pg_page` ADD KEY `idx_page_path_norm` (`path_norm`);
    END IF;
END$$
DELIMITER ;

CALL `add_page_path_module_slug`();
DROP PROCEDURE IF EXISTS `add_page_path_module_slug`;

-- 存量页面的 path / path_norm 保持 NULL，继续按 /<pageId> 访问，不做强制迁移。
-- 存量模块的 slug 由 free-page 启动时自动回填（SlugBackfillRunner），
-- 因为 kebab 转换规则必须与运行期生成保持一致，不放在 SQL 里做字符串体操。
