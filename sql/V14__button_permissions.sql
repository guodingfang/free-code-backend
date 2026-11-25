-- 按钮级权限点（sys_menu.type=button）
-- 管理员默认全部授予；其他角色由管理端按需勾选。
--
-- ⚠️ 必须自带库上下文与表存在性守卫：
--    本文件字典序排在 V1__init_system.sql 之前，docker-entrypoint 执行时既没有默认库、
--    sys_menu 也还没建出来。早期版本直接 INSERT，报
--    ERROR 1046 No database selected 并中止整个初始化（实测全新卷复现）。
--    这些按钮权限点已直接写进 V1__init_system.sql，所以全新卷本脚本无事可做。
-- 容器内 mysql 客户端默认 character_set_client=latin1，不加这行中文注释会被双重编码成乱码
SET NAMES utf8mb4;

CREATE DATABASE IF NOT EXISTS `free_system`
    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE `free_system`;

SET @menu_exists := (SELECT COUNT(*) FROM information_schema.TABLES
    WHERE TABLE_SCHEMA = 'free_system' AND TABLE_NAME = 'sys_menu');
SET @role_menu_exists := (SELECT COUNT(*) FROM information_schema.TABLES
    WHERE TABLE_SCHEMA = 'free_system' AND TABLE_NAME = 'sys_role_menu');

SET @sql := IF(@menu_exists > 0,
    'INSERT IGNORE INTO `sys_menu` (`id`, `parent_id`, `code`, `label`, `icon`, `path`, `sort`, `visible`, `type`) VALUES
      (920000000000000001, 2, ''page:create'',  ''新建页面'', NULL, NULL, 101, 0, ''button''),
      (920000000000000002, 2, ''page:update'',  ''编辑页面'', NULL, NULL, 102, 0, ''button''),
      (920000000000000003, 2, ''page:publish'', ''发布页面'', NULL, NULL, 103, 0, ''button''),
      (920000000000000004, 2, ''page:delete'',  ''删除页面'', NULL, NULL, 104, 0, ''button''),
      (920000000000000005, 2, ''page:acl'',     ''页面权限'', NULL, NULL, 105, 0, ''button''),
      (920000000000000006, 2, ''page:rollback'',''回滚页面'', NULL, NULL, 106, 0, ''button''),
      (920000000000000007, 2118186969765416962, ''knowledge:doc:upload'', ''上传文档'', NULL, NULL, 201, 0, ''button''),
      (920000000000000008, 2118186969765416962, ''knowledge:doc:delete'', ''删除文档'', NULL, NULL, 202, 0, ''button''),
      (920000000000000009, 2118186969765416962, ''knowledge:doc:acl'',    ''文档权限'', NULL, NULL, 203, 0, ''button''),
      (920000000000000010, 2118186970298093570, ''knowledge:metric:manage'', ''指标管理'', NULL, NULL, 301, 0, ''button''),
      (920000000000000011, 2118186969765416962, ''knowledge:doc:update'', ''编辑文档'', NULL, NULL, 204, 0, ''button'')',
    'DO 0');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @sql := IF(@role_menu_exists > 0,
    'INSERT IGNORE INTO `sys_role_menu` (`role_id`, `menu_id`) VALUES
      (1, 920000000000000001),(1, 920000000000000002),(1, 920000000000000003),
      (1, 920000000000000004),(1, 920000000000000005),(1, 920000000000000006),
      (1, 920000000000000007),(1, 920000000000000008),(1, 920000000000000009),
      (1, 920000000000000010),(1, 920000000000000011)',
    'DO 0');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
