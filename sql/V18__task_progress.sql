-- V18: task progress and cooperative cancellation
-- 列注释写在这里，全新数据卷建表即有；已有数据卷由 V24__fix_table_comments.sql 补齐。
--
-- ⚠️ 必须自带库上下文（同 V17）：执行时没有默认库。
--    另加表存在性守卫 —— 本文件排在 V17 之后，正常顺序下表一定存在；
--    但若单独执行本文件或顺序被打乱，无守卫会报 ERROR 1146 并中止整个初始化。
-- 容器内 mysql 客户端默认 character_set_client=latin1，不加这行中文注释会被双重编码成乱码
SET NAMES utf8mb4;

CREATE DATABASE IF NOT EXISTS `free_knowledge`
    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE `free_knowledge`;

SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.TABLES
    WHERE TABLE_SCHEMA = 'free_knowledge' AND TABLE_NAME = 'rq_task');

SET @sql := IF(@tbl_exists > 0,
    'ALTER TABLE `rq_task`
      ADD COLUMN `progress` INT NOT NULL DEFAULT 0
          COMMENT ''进度百分比 0–100（逐条上报，不是心跳）'',
      ADD COLUMN `stage` VARCHAR(64) DEFAULT NULL
          COMMENT ''当前阶段描述（如「识别第 3/8 页」）'',
      ADD COLUMN `cancel_requested` TINYINT NOT NULL DEFAULT 0
          COMMENT ''取消标记：1 表示请求取消，handler 在检查点自行退出''',
    'DO 0');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
