-- =====================================================
-- V31: 页面版本号语义化（1.0.x）
--
-- pg_page.version / pg_page_version.version / pg_page_env.version 由 INT 改为 VARCHAR(20)，
-- 历史整数按补丁位平移（14 → 1.0.14）；rq_page_index.published_version 同步改为字符串。
--
-- 幂等：MODIFY 到 VARCHAR 可重复执行；UPDATE 只处理纯数字的历史值，
-- 已迁移的 1.0.N 不会被二次拼接。
--
-- 注意：本仓库迁移文件按文件名字典序执行（V31 早于 V4 / V8），全新数据卷上
-- pg_page_env 与 rq_page_index 可能还没建表，所以这两张表按存在性守卫；
-- V4 / V8 的建表 DDL 已直接写成 VARCHAR(20)。
-- =====================================================

SET NAMES utf8mb4;

USE `free_page`;

UPDATE `pg_page` SET `version` = 0 WHERE `version` IS NULL;

ALTER TABLE `pg_page`
    MODIFY COLUMN `version` VARCHAR(20) NOT NULL DEFAULT '1.0.0'
        COMMENT '当前版本号（语义化 1.0.x，对应 pg_page_version.version）';
UPDATE `pg_page` SET `version` = CONCAT('1.0.', `version`) WHERE `version` REGEXP '^[0-9]+$';

ALTER TABLE `pg_page_version`
    MODIFY COLUMN `version` VARCHAR(20) NOT NULL
        COMMENT '版本号（语义化 1.0.x），与 page_id 联合唯一';
UPDATE `pg_page_version` SET `version` = CONCAT('1.0.', `version`) WHERE `version` REGEXP '^[0-9]+$';

-- pg_page_env（V4 才有；全新库还没建表时跳过，由 V4 直接建 VARCHAR 列）
SET @has_env := (
    SELECT COUNT(*) FROM information_schema.TABLES
    WHERE TABLE_SCHEMA = 'free_page' AND TABLE_NAME = 'pg_page_env'
);
SET @sql := IF(@has_env > 0,
    'ALTER TABLE `pg_page_env` MODIFY COLUMN `version` VARCHAR(20) NOT NULL
        COMMENT ''当前指向的版本号（语义化 1.0.x）''',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
SET @sql := IF(@has_env > 0,
    'UPDATE `pg_page_env` SET `version` = CONCAT(''1.0.'', `version`)
        WHERE `version` REGEXP ''^[0-9]+$''',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- knowledge: rq_page_index.published_version（V8 才有；全新库还没建表时跳过）
SET @has_page_index := (
    SELECT COUNT(*) FROM information_schema.TABLES
    WHERE TABLE_SCHEMA = 'free_knowledge' AND TABLE_NAME = 'rq_page_index'
);
SET @sql := IF(@has_page_index > 0,
    'ALTER TABLE `free_knowledge`.`rq_page_index`
        MODIFY COLUMN `published_version` VARCHAR(20) DEFAULT NULL
            COMMENT ''建立索引时页面的发布版本号（语义化 1.0.x）''',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
SET @sql := IF(@has_page_index > 0,
    'UPDATE `free_knowledge`.`rq_page_index`
        SET `published_version` = CONCAT(''1.0.'', `published_version`)
        WHERE `published_version` REGEXP ''^[0-9]+$''',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
