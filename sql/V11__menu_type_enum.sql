-- =====================================================
-- V11: sys_menu.type 改为字符串枚举（catalog / menu / button）
--
-- 旧约定：TINYINT 1=菜单，2=按钮/权限点，无法表达「目录」。
-- 新约定：
--   catalog 目录：只做分组，通常有子节点、不对应路由
--   menu    菜单：对应前端路由
--   button  按钮：按钮级权限点
--
-- 迁移规则（只对旧数字生效，可重复执行）：
--   type=1 且存在子节点 -> catalog
--   type=1             -> menu
--   type=2             -> button
--
-- 幂等：先按 information_schema 判断列类型，已是 VARCHAR 则跳过 ALTER。
-- 注意：sql/ 目录只在 MySQL 数据卷为空时由 initdb 执行；已有库需手工执行：
--   docker exec -i free-mysql mysql -uroot -proot < sql/V11__menu_type_enum.sql
-- =====================================================

SET NAMES utf8mb4;

-- 1. 先把 NULL 归为旧值 1（menu），避免改成 NOT NULL 时失败
UPDATE `free_system`.`sys_menu` SET `type` = '1' WHERE `type` IS NULL;

-- 2. TINYINT -> VARCHAR
SET @is_varchar = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'free_system'
      AND TABLE_NAME = 'sys_menu'
      AND COLUMN_NAME = 'type'
      AND DATA_TYPE = 'varchar'
);
SET @ddl = IF(@is_varchar = 0,
    'ALTER TABLE `free_system`.`sys_menu` MODIFY COLUMN `type` VARCHAR(20) NOT NULL DEFAULT ''menu'' COMMENT ''类型：catalog 目录 / menu 菜单 / button 按钮''',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 3. 旧数字值映射到新枚举；有子节点的菜单升级为目录
UPDATE `free_system`.`sys_menu` m
LEFT JOIN (
    SELECT `parent_id`, COUNT(*) AS child_count
    FROM `free_system`.`sys_menu`
    GROUP BY `parent_id`
) c ON c.`parent_id` = m.`id`
SET m.`type` = CASE
    WHEN m.`type` = '1' AND COALESCE(c.child_count, 0) > 0 THEN 'catalog'
    WHEN m.`type` = '1' THEN 'menu'
    WHEN m.`type` = '2' THEN 'button'
    ELSE m.`type`
END
WHERE m.`type` IN ('1', '2');
