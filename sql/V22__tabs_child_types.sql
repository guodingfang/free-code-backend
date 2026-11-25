-- Tabs 的合法子组件：Tab -> TabPanelPage
--
-- 背景：`pg_component` 里 Tabs.child_types 原本是 ["Tab"]，但库里**没有 code='Tab' 的组件**
-- （只有 Tabs / TabPanelPage / TablePro）。于是：
--   1) 校验器为了不误报，专门把 `Tab` 从「未知组件」里豁免掉，掩盖了这个不一致；
--   2) 模型按契约输出 Tabs > Tab > TabPanelPage，编辑器不认识 Tab 这一层，
--      标签页区域渲染成空白 —— 实测同一份 schema 只删掉 Tab 层，canvas 从 0 变 2，三次复现。
--
-- 正确结构是两层：Tabs > TabPanelPage，页签标题取面板的 config.props.title。
--
-- 幂等：重复执行结果一致。
--
-- ⚠️ 必须做列存在性守卫：本文件字典序排在 V6__merge_component_config.sql 之前，
--    而 `pg_component.child_types` 是 V6 才 ADD COLUMN 的（V1 建的是 pg_component_config）。
--    全新数据卷执行到这里时该列还不存在，直接 UPDATE 会报
--    ERROR 1054 Unknown column 'child_types'，mysql 批处理遇错即停，整个初始化就此中止
--    （实测全新卷复现，已修）。
--    全新数据卷上 pg_component 本来也没有组件行（组件由知识域同步写入），所以本脚本
--    在那种环境下无事可做；它的作用对象是已有数据卷。

-- 容器内 mysql 客户端默认 character_set_client=latin1，不加这行中文注释会被双重编码成乱码
SET NAMES utf8mb4;

SET @col_exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'free_page' AND TABLE_NAME = 'pg_component'
      AND COLUMN_NAME = 'child_types');

SET @sql := IF(@col_exists > 0,
    'UPDATE `free_page`.`pg_component`
        SET `child_types` = ''["TabPanelPage"]''
      WHERE `code` = ''Tabs''
        AND `deleted` = 0
        AND `child_types` <> ''["TabPanelPage"]''',
    'DO 0');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
