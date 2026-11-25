-- V23: 生成质量的按钮级权限点
--
-- 为什么拆成两个而不是复用 ai:eval:manage：
--   「跑一次回归」是日常动作（改了 prompt 想验证一下），
--   「改判据 / 改能力规则 / 改基线」是口径变更，影响后续所有评测结论。
--   合成一个权限的结果只有两种：要么人人能改判据（危险），
--   要么人人不能跑评测（那就回到"只能找后端跑脚本"）。
--
--   ai:eval:run     → 发起评测任务、取消任务、runner 认领/上报
--   ai:eval:manage  → 用例集导入/切换/单条增删、判据保存、能力规则保存、基线保存、
--                     变体提出/裁决、建议生成/裁决/回写
--
-- admin 角色由 AuthServiceImpl.isAdmin 直接拿 "*"，这里的授权是给非 admin 角色的兜底。
--
-- ⚠️ 两个坑，都按 V19 的处理方式来：
--   1. 执行顺序：docker-entrypoint 按文件名字典序执行，'V23' < 'V1__init_*'（'23' < '_'），
--      全新数据卷上本脚本先于 sys_menu 创建执行。所以先查 information_schema，
--      表不存在时整段跳过，否则建库阶段会直接报错中断。
--      全新数据卷需等 V1 建完表后手工跑本脚本一次。
--   2. 编码：label 一律写成十六进制字面量 + CONVERT(... USING utf8mb4)（同 V16/V19 做法），
--      不用中文字面量。Windows PowerShell 5.1 下 `Get-Content -Raw | docker exec -i mysql`
--      会以 GBK 读 UTF-8 文件，把中文写成双重编码的乱码。
--      注意：不要把 0x... 赋给变量再 CONCAT —— 那是 binary，拼出来的是原始字节。
--
-- 可重复执行：固定 id + INSERT IGNORE；末尾 UPDATE 会把已写坏的 label 修回来。
--
-- 执行（推荐 cmd / bash 重定向，传原始字节）：
--   cmd /c "docker exec -i free-mysql mysql -uroot -proot < sql\V23__ai_eval_permissions.sql"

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

-- 生成质量-运行评测   E7949FE68890E8B4A8E9878F2DE8BF90E8A18CE8AF84E6B58B
-- 生成质量-口径管理   E7949FE68890E8B4A8E9878F2DE58FA3E5BE84E7AEA1E79086

SET @sql := IF(@menu_exists > 0,
    'INSERT IGNORE INTO `sys_menu` (`id`, `parent_id`, `code`, `label`, `icon`, `path`, `sort`, `visible`, `type`) VALUES
     (920000000000000015, 2118186969765416962, ''ai:eval:run'',    CONVERT(0xE7949FE68890E8B4A8E9878F2DE8BF90E8A18CE8AF84E6B58B USING utf8mb4), NULL, NULL, 208, 0, ''button''),
     (920000000000000016, 2118186969765416962, ''ai:eval:manage'', CONVERT(0xE7949FE68890E8B4A8E9878F2DE58FA3E5BE84E7AEA1E79086 USING utf8mb4), NULL, NULL, 209, 0, ''button'')',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 修复历史上被写坏的 label（例如经 PowerShell 管道导入过的库）
SET @sql := IF(@menu_exists > 0,
    'UPDATE `sys_menu` SET `label` = CASE `code`
        WHEN ''ai:eval:run''    THEN CONVERT(0xE7949FE68890E8B4A8E9878F2DE8BF90E8A18CE8AF84E6B58B USING utf8mb4)
        WHEN ''ai:eval:manage'' THEN CONVERT(0xE7949FE68890E8B4A8E9878F2DE58FA3E5BE84E7AEA1E79086 USING utf8mb4)
     END
     WHERE `code` IN (''ai:eval:run'', ''ai:eval:manage'')
       AND `label` <> CASE `code`
        WHEN ''ai:eval:run''    THEN CONVERT(0xE7949FE68890E8B4A8E9878F2DE8BF90E8A18CE8AF84E6B58B USING utf8mb4)
        WHEN ''ai:eval:manage'' THEN CONVERT(0xE7949FE68890E8B4A8E9878F2DE58FA3E5BE84E7AEA1E79086 USING utf8mb4)
     END',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 只授给 role_id = 1（内置管理员角色）；其它角色由管理员在角色管理页勾选
SET @sql := IF(@role_menu_exists > 0,
    'INSERT IGNORE INTO `sys_role_menu` (`role_id`, `menu_id`) VALUES
     (1, 920000000000000015),
     (1, 920000000000000016)',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
