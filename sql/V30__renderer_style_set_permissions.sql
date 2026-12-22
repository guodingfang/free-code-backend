-- V30: 渲染器父应用 / 样式集编辑的按钮级权限点
--
-- 背景（2026-12-22）：渲染器父应用支持登录后新建 / 编辑样式集并写回模块 styleSetIds。
-- 样式集 create / update / delete 与模块 update 之前没有 @RequirePerm，任意登录账号都能
-- 修改全局样式集、改任意模块的 envs / interceptors。这里补四个权限码：
--
--   styleSet:create  → POST /api/styleSets/create
--   styleSet:update  → POST /api/styleSets/update
--   styleSet:delete  → POST /api/styleSets/delete
--   module:update    → POST /api/modules/update、/api/modules/style-sets、/api/modules/material-spaces
--
-- admin 角色由 AuthServiceImpl.isAdmin 直接拿 "*"，这里的授权是给非 admin 角色的兜底；
-- 其它角色需要在「角色管理」里勾选（已登录用户需刷新权限快照 / 重新登录才生效）。
--
-- 可重复执行：固定 id + INSERT IGNORE；label 用十六进制字面量，避免 Windows PowerShell
-- 管道以 GBK 读 UTF-8 文件时把中文写成双重编码乱码（同 V16 / V19 / V23 做法）。

SET NAMES utf8mb4;

USE `free_system`;

SET @db := COALESCE(DATABASE(), 'free_system');

SET @menu_exists := (
    SELECT COUNT(*) FROM information_schema.TABLES
    WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'sys_menu'
);
SET @role_menu_exists := (
    SELECT COUNT(*) FROM information_schema.TABLES
    WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'sys_role_menu'
);

-- 新建样式集  E696B0E5BBBAE6A0B7E5BC8FE99B86
-- 编辑样式集  E7BC96E8BE91E6A0B7E5BC8FE99B86
-- 删除样式集  E588A0E999A4E6A0B7E5BC8FE99B86
-- 编辑模块    E7BC96E8BE91E6A8A1E59D97

SET @sql := IF(@menu_exists > 0,
    'INSERT IGNORE INTO `sys_menu` (`id`, `parent_id`, `code`, `label`, `icon`, `path`, `sort`, `visible`, `type`) VALUES
     (920000000000000017, 10, ''styleSet:create'', CONVERT(0xE696B0E5BBBAE6A0B7E5BC8FE99B86 USING utf8mb4), NULL, NULL, 401, 0, ''button''),
     (920000000000000018, 10, ''styleSet:update'', CONVERT(0xE7BC96E8BE91E6A0B7E5BC8FE99B86 USING utf8mb4), NULL, NULL, 402, 0, ''button''),
     (920000000000000019, 10, ''styleSet:delete'', CONVERT(0xE588A0E999A4E6A0B7E5BC8FE99B86 USING utf8mb4), NULL, NULL, 403, 0, ''button''),
     (920000000000000020, 4,  ''module:update'',    CONVERT(0xE7BC96E8BE91E6A8A1E59D97 USING utf8mb4), NULL, NULL, 401, 0, ''button'')',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 修复历史上被写坏的 label（例如经 PowerShell 管道导入过的库）
SET @sql := IF(@menu_exists > 0,
    'UPDATE `sys_menu` SET `label` = CASE `code`
        WHEN ''styleSet:create'' THEN CONVERT(0xE696B0E5BBBAE6A0B7E5BC8FE99B86 USING utf8mb4)
        WHEN ''styleSet:update'' THEN CONVERT(0xE7BC96E8BE91E6A0B7E5BC8FE99B86 USING utf8mb4)
        WHEN ''styleSet:delete'' THEN CONVERT(0xE588A0E999A4E6A0B7E5BC8FE99B86 USING utf8mb4)
        WHEN ''module:update''    THEN CONVERT(0xE7BC96E8BE91E6A8A1E59D97 USING utf8mb4)
     END
     WHERE `code` IN (''styleSet:create'', ''styleSet:update'', ''styleSet:delete'', ''module:update'')
       AND `label` <> CASE `code`
        WHEN ''styleSet:create'' THEN CONVERT(0xE696B0E5BBBAE6A0B7E5BC8FE99B86 USING utf8mb4)
        WHEN ''styleSet:update'' THEN CONVERT(0xE7BC96E8BE91E6A0B7E5BC8FE99B86 USING utf8mb4)
        WHEN ''styleSet:delete'' THEN CONVERT(0xE588A0E999A4E6A0B7E5BC8FE99B86 USING utf8mb4)
        WHEN ''module:update''    THEN CONVERT(0xE7BC96E8BE91E6A8A1E59D97 USING utf8mb4)
     END',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 只授给 role_id = 1（内置管理员角色）；其它角色由管理员在角色管理页勾选
SET @sql := IF(@role_menu_exists > 0,
    'INSERT IGNORE INTO `sys_role_menu` (`role_id`, `menu_id`) VALUES
     (1, 920000000000000017),
     (1, 920000000000000018),
     (1, 920000000000000019),
     (1, 920000000000000020)',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
