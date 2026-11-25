-- V16: repair double-encoded labels of button permissions.
-- Labels are written as UTF-8 hex so the migration does not depend on mysql client charset.
-- （这是迁移脚本里写中文的推荐做法：不依赖 --default-character-set，也不会再产生二次编码乱码。）
--
-- ⚠️ 必须自带库上下文与表存在性守卫：
--    本文件字典序排在 V1__init_system.sql 之前，docker-entrypoint 执行时既没有默认库、
--    sys_menu 也还没建出来。早期版本直接 UPDATE，报 ERROR 1046 No database selected
--    并中止整个初始化（实测全新卷复现）。
--
-- 实现说明：PREPARE 只接受**单条**语句，所以 11 条修补合并成一条
-- `UPDATE ... CASE id`；用 (`id`,`code`) 成对匹配，避免只按 id 误改。
-- 容器内 mysql 客户端默认 character_set_client=latin1，不加这行中文注释会被双重编码成乱码
SET NAMES utf8mb4;

CREATE DATABASE IF NOT EXISTS `free_system`
    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE `free_system`;

SET @menu_exists := (SELECT COUNT(*) FROM information_schema.TABLES
    WHERE TABLE_SCHEMA = 'free_system' AND TABLE_NAME = 'sys_menu');

SET @sql := IF(@menu_exists > 0,
    'UPDATE `sys_menu` SET `label` = CASE `id`
        WHEN 920000000000000001 THEN CONVERT(0xE696B0E5BBBAE9A1B5E99DA2 USING utf8mb4)
        WHEN 920000000000000002 THEN CONVERT(0xE7BC96E8BE91E9A1B5E99DA2 USING utf8mb4)
        WHEN 920000000000000003 THEN CONVERT(0xE58F91E5B883E9A1B5E99DA2 USING utf8mb4)
        WHEN 920000000000000004 THEN CONVERT(0xE588A0E999A4E9A1B5E99DA2 USING utf8mb4)
        WHEN 920000000000000005 THEN CONVERT(0xE9A1B5E99DA2E69D83E99990 USING utf8mb4)
        WHEN 920000000000000006 THEN CONVERT(0xE59B9EE6BB9AE9A1B5E99DA2 USING utf8mb4)
        WHEN 920000000000000007 THEN CONVERT(0xE4B88AE4BCA0E69687E6A1A3 USING utf8mb4)
        WHEN 920000000000000008 THEN CONVERT(0xE588A0E999A4E69687E6A1A3 USING utf8mb4)
        WHEN 920000000000000009 THEN CONVERT(0xE69687E6A1A3E69D83E99990 USING utf8mb4)
        WHEN 920000000000000010 THEN CONVERT(0xE68C87E6A087E7AEA1E79086 USING utf8mb4)
        WHEN 920000000000000011 THEN CONVERT(0xE7BC96E8BE91E69687E6A1A3 USING utf8mb4)
        ELSE `label`
      END
      WHERE (`id`, `code`) IN (
        (920000000000000001, ''page:create''),
        (920000000000000002, ''page:update''),
        (920000000000000003, ''page:publish''),
        (920000000000000004, ''page:delete''),
        (920000000000000005, ''page:acl''),
        (920000000000000006, ''page:rollback''),
        (920000000000000007, ''knowledge:doc:upload''),
        (920000000000000008, ''knowledge:doc:delete''),
        (920000000000000009, ''knowledge:doc:acl''),
        (920000000000000010, ''knowledge:metric:manage''),
        (920000000000000011, ''knowledge:doc:update'')
      )',
    'DO 0');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
