-- =====================================================
-- V6: 组件注册表并入 pg_component（去掉 pg_component_config）
--
-- 背景：pg_component（组件资产）与 pg_component_config（组件注册表）本质上是
--       同一批组件的两种视角，两表并存导致同一组件要登记两次、id 无法互认。
--       合并后所有组件都存 pg_component，用 type 区分类别：
--         system    —— 系统（基础）组件，前端内置渲染器实现
--         composite —— 组合（自定义）组件，content 存 Mongo 的子树快照
--         business  —— 业务组件，面向具体业务场景封装
--
-- 字段语义：
--   code         —— 组件类型编码，对应 PageSchema element.type（原 pg_component_config.type）
--   type         —— 组件类别（system / composite / business），原 kind/source
--   group_name   —— 编辑器组件面板分组
--   sort         —— 面板排序
--   status       —— 0 停用 / 1 启用 / 2 下线 / 3 废弃；原 disabled 折算为 status
--   child_types  —— 允许包含的子组件类型
--   schema_ref   —— MongoDB component_schemas _id，system / business 组件的描述符
--                   （整份前端 *Schema.ts：attrs / config / events / slots）
--   content_ref  —— MongoDB component_contents _id，composite 组件的组合结构
--                   （只存由基础组件搭出来的样式/结构，不存描述符）
--
-- 两类组件的内容分工：
--   system / business → schema_ref 有值，content_ref 为空
--   composite         → content_ref 有值，schema_ref 为空
--
-- 唯一性：软删除下 code 仍需唯一，用函数唯一索引实现
--   IF(deleted = 0, code, NULL) —— 已删除行取 NULL，可重复；未删除行 code 唯一。
--   （MySQL 8.0.13+ 支持函数索引，本仓 mysql:8.0 满足。）
--
-- 兼容性：/api/component-configs/* 接口保留，改为从 pg_component 投影出旧字段
--   （type=code、source=system/custom、disabled=status!=1）；defaultConfig 从
--   component_schemas.schema.config 批量补齐，前端无需改动。
-- =====================================================

-- 容器内 mysql 客户端默认 character_set_client=latin1，不加这行中文注释会被双重编码成乱码
SET NAMES utf8mb4;

ALTER TABLE `free_page`.`pg_component`
    ADD COLUMN `type` VARCHAR(20) NOT NULL DEFAULT 'system'
        COMMENT '组件类别：system 系统基础 / composite 组合自定义 / business 业务组件' AFTER `code`,
    ADD COLUMN `group_name` VARCHAR(50) DEFAULT NULL COMMENT '编辑器组件面板分组' AFTER `description`,
    ADD COLUMN `sort` INT NOT NULL DEFAULT 0 COMMENT '面板排序' AFTER `status`,
    ADD COLUMN `child_types` JSON DEFAULT NULL COMMENT '允许包含的子组件类型' AFTER `sort`,
    ADD COLUMN `schema_ref` VARCHAR(100) DEFAULT NULL
        COMMENT 'MongoDB component_schemas _id：system/business 组件描述符' AFTER `child_types`,
    DROP COLUMN `module_id`,
    DROP COLUMN `visibility`;

-- 合并前 pg_component 里的存量行都是「组件资产」（自定义组件），不是系统组件；
-- 系统组件原先只存在于 pg_component_config，下面会显式按 system/composite 插入。
UPDATE `free_page`.`pg_component` SET `type` = 'composite' WHERE `type` = 'system';

-- 存量注册表项并入组件表（尽力而为；没有 pg_component_config 的库此句为空操作）
-- 旧 default_config 无法在 SQL 里写入 Mongo，不迁移；本仓 init 脚本无种子数据，实际影响为空。
INSERT INTO `free_page`.`pg_component`
    (`id`, `code`, `name`, `type`, `group_name`, `description`, `status`, `sort`,
     `version`, `child_types`, `deleted`, `created_at`, `updated_at`)
SELECT c.`id`, c.`type`, COALESCE(c.`name`, c.`type`),
       CASE WHEN c.`source` = 'system' THEN 'system' ELSE 'composite' END,
       c.`group_name`, NULL,
       CASE WHEN c.`disabled` = 1 THEN 0 ELSE 1 END,
       COALESCE(c.`sort`, 0), NULL,
       c.`child_types`, c.`deleted`, c.`created_at`, c.`updated_at`
FROM `free_page`.`pg_component_config` c
WHERE NOT EXISTS (
        SELECT 1 FROM `free_page`.`pg_component` p
        WHERE p.`id` = c.`id`
           OR (p.`deleted` = 0 AND c.`deleted` = 0 AND p.`code` = c.`type`)
      );

DROP TABLE IF EXISTS `free_page`.`pg_component_config`;

-- 注意：若存量 pg_component 已存在重复的未删除 code，建索引会失败；
-- 请先执行下面这条查询清理重复后再执行 ALTER。
-- SELECT code, COUNT(*) FROM free_page.pg_component WHERE deleted = 0 AND code IS NOT NULL
--  GROUP BY code HAVING COUNT(*) > 1;

ALTER TABLE `free_page`.`pg_component`
    ADD UNIQUE KEY `uk_code_active` ((IF(`deleted` = 0, `code`, NULL))),
    ADD KEY `idx_pg_component_type` (`type`),
    ADD KEY `idx_pg_component_sort` (`sort`);
