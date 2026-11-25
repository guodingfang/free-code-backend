-- V19: 知识域运维接口的按钮级权限点
--
-- 任务中心（/api/knowledge/tasks/*）：读 list/detail/stats 要 knowledge:task:view，
--   写 enqueue/retry/cancel/cleanup 要 knowledge:task:manage（cleanup 会物理删行）。
-- embedding/rebuild、page-index/rebuild、components/sync 属运维动作，统一 knowledge:ops:manage。
-- admin 角色由 AuthServiceImpl.isAdmin 直接拿 "*"，这里的授权是给非 admin 角色的兜底。
--
-- ⚠️ 两个坑，两个都已处理：
--   1. 执行顺序：docker-entrypoint 按文件名字典序执行，'V19' < 'V1__init_*'（'9' < '_'），
--      全新数据卷上本脚本先于 sys_menu 创建执行。这里先查 information_schema，
--      表不存在时整段跳过，否则建库阶段会直接报错中断。
--      全新数据卷需等 V1 建完表后再手工跑本脚本一次。
--   2. 编码：label 一律写成十六进制字面量 + CONVERT(... USING utf8mb4)（同 V16 的做法），
--      不用中文直字面量。Windows PowerShell 5.1 下 `Get-Content -Raw | docker exec -i mysql`
--      会以 GBK 读 UTF-8 文件，把中文写成双重编码的乱码（V14 的 label 就是被 V16 这样补救的）。
--      十六进制写法与客户端编码无关，任何方式执行结果都一致。
--      注意：不要把 0x... 赋给变量再 CONCAT 进语句 —— 那是 binary，拼出来的是原始字节。
--
-- 可重复执行：固定 id + INSERT IGNORE；末尾 UPDATE 会把已写坏的 label 修正回来。
--
-- 执行（推荐 cmd / bash 重定向，传原始字节）：
--   cmd /c "docker exec -i free-mysql mysql -uroot -proot < sql\V19__knowledge_ops_permissions.sql"
--   注意 zsh 会对 `?` 做通配，参数里带 query 的旧写法不适用于本文件。

-- 容器内 mysql 客户端默认 character_set_client=latin1，不加这行中文注释会被双重编码成乱码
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

-- 任务中心查看 / 任务中心管理 / 知识运维操作（UTF-8 十六进制）
--   任务中心查看 E4BBBBE58AA1E4B8ADE5BF83E69FA5E79C8B
--   任务中心管理 E4BBBBE58AA1E4B8ADE5BF83E7AEA1E79086
--   知识运维操作 E79FA5E8AF86E8BF90E7BBB4E6938DE4BD9C

SET @sql := IF(@menu_exists > 0,
    'INSERT IGNORE INTO `sys_menu` (`id`, `parent_id`, `code`, `label`, `icon`, `path`, `sort`, `visible`, `type`) VALUES
     (920000000000000012, 2118186969765416962, ''knowledge:task:view'',   CONVERT(0xE4BBBBE58AA1E4B8ADE5BF83E69FA5E79C8B USING utf8mb4), NULL, NULL, 205, 0, ''button''),
     (920000000000000013, 2118186969765416962, ''knowledge:task:manage'', CONVERT(0xE4BBBBE58AA1E4B8ADE5BF83E7AEA1E79086 USING utf8mb4), NULL, NULL, 206, 0, ''button''),
     (920000000000000014, 2118186969765416962, ''knowledge:ops:manage'',  CONVERT(0xE79FA5E8AF86E8BF90E7BBB4E6938DE4BD9C USING utf8mb4), NULL, NULL, 207, 0, ''button'')',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 修正历史上被写坏的 label（例如经 PowerShell 管道导入过的库）
SET @sql := IF(@menu_exists > 0,
    'UPDATE `sys_menu` SET `label` = CASE `code`
        WHEN ''knowledge:task:view''   THEN CONVERT(0xE4BBBBE58AA1E4B8ADE5BF83E69FA5E79C8B USING utf8mb4)
        WHEN ''knowledge:task:manage'' THEN CONVERT(0xE4BBBBE58AA1E4B8ADE5BF83E7AEA1E79086 USING utf8mb4)
        WHEN ''knowledge:ops:manage''  THEN CONVERT(0xE79FA5E8AF86E8BF90E7BBB4E6938DE4BD9C USING utf8mb4)
     END
     WHERE `code` IN (''knowledge:task:view'', ''knowledge:task:manage'', ''knowledge:ops:manage'')
       AND `label` <> CASE `code`
        WHEN ''knowledge:task:view''   THEN CONVERT(0xE4BBBBE58AA1E4B8ADE5BF83E69FA5E79C8B USING utf8mb4)
        WHEN ''knowledge:task:manage'' THEN CONVERT(0xE4BBBBE58AA1E4B8ADE5BF83E7AEA1E79086 USING utf8mb4)
        WHEN ''knowledge:ops:manage''  THEN CONVERT(0xE79FA5E8AF86E8BF90E7BBB4E6938DE4BD9C USING utf8mb4)
     END',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @sql := IF(@role_menu_exists > 0,
    'INSERT IGNORE INTO `sys_role_menu` (`role_id`, `menu_id`) VALUES
     (1, 920000000000000012),
     (1, 920000000000000013),
     (1, 920000000000000014)',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
