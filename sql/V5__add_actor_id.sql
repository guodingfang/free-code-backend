-- =====================================================
-- V5: 操作者稳定 ID（C 方案：id + 名称快照）
--
-- 背景：author / operator 只存用户名，用户名变更后无法关联到具体用户，
--       且前端可通过请求体伪造 author / operator。新方案写入时同时记录：
--         *_id   —— 稳定身份，用于筛选、权限、追溯
--         *_name —— 写入时的用户名快照，用于展示与历史留痕
--
-- 读取策略：
--   - 页面 / 模板 / 组件列表：按 author_id 批量解析现名，失败回退 author 快照
--   - 版本 / 部署 / 审计日志：直接使用 operator 快照，不解析现名
--
-- 说明：MySQL 8.0 不支持 ALTER TABLE ... ADD COLUMN IF NOT EXISTS，
--       本脚本按迁移脚本只执行一次；已有库请手工执行或在发布流程中执行。
-- =====================================================

-- ---------- free_page ----------

-- 容器内 mysql 客户端默认 character_set_client=latin1，不加这行中文注释会被双重编码成乱码
SET NAMES utf8mb4;

ALTER TABLE `free_page`.`pg_page`
    ADD COLUMN `author_id` BIGINT DEFAULT NULL COMMENT '创建者用户 ID，逻辑引用 free_system.sys_user.id' AFTER `author`,
    ADD KEY `idx_pg_page_author_id` (`author_id`);

ALTER TABLE `free_page`.`pg_template`
    ADD COLUMN `author_id` BIGINT DEFAULT NULL COMMENT '创建者用户 ID，逻辑引用 free_system.sys_user.id' AFTER `author`,
    ADD KEY `idx_pg_template_author_id` (`author_id`);

ALTER TABLE `free_page`.`pg_component`
    ADD COLUMN `author_id` BIGINT DEFAULT NULL COMMENT '创建者用户 ID，逻辑引用 free_system.sys_user.id' AFTER `author`,
    ADD KEY `idx_pg_component_author_id` (`author_id`);

ALTER TABLE `free_page`.`pg_page_version`
    ADD COLUMN `operator_id` BIGINT DEFAULT NULL COMMENT '操作人用户 ID，逻辑引用 free_system.sys_user.id' AFTER `operator`,
    ADD KEY `idx_pg_page_version_operator_id` (`operator_id`);

ALTER TABLE `free_page`.`pg_page_env`
    ADD COLUMN `operator_id` BIGINT DEFAULT NULL COMMENT '部署人用户 ID，逻辑引用 free_system.sys_user.id' AFTER `operator`,
    ADD KEY `idx_pg_page_env_operator_id` (`operator_id`);

-- ---------- free_system ----------

ALTER TABLE `free_system`.`sys_log`
    ADD COLUMN `operator_id` BIGINT DEFAULT NULL COMMENT '操作人用户 ID，逻辑引用 sys_user.id' AFTER `operator`,
    ADD KEY `idx_sys_log_operator_id` (`operator_id`);

-- ---------- 存量回填（尽力而为） ----------
-- 用户名是当前值；历史上改过名的用户无法准确回填，保持 NULL 即可。
-- 如果执行账号没有跨库权限，请由 DBA 分库执行或跳过。

UPDATE `free_page`.`pg_page` p
JOIN `free_system`.`sys_user` u ON u.`username` = p.`author` AND u.`deleted` = 0
SET p.`author_id` = u.`id`
WHERE p.`author_id` IS NULL AND p.`author` IS NOT NULL;

UPDATE `free_page`.`pg_template` t
JOIN `free_system`.`sys_user` u ON u.`username` = t.`author` AND u.`deleted` = 0
SET t.`author_id` = u.`id`
WHERE t.`author_id` IS NULL AND t.`author` IS NOT NULL;

UPDATE `free_page`.`pg_component` c
JOIN `free_system`.`sys_user` u ON u.`username` = c.`author` AND u.`deleted` = 0
SET c.`author_id` = u.`id`
WHERE c.`author_id` IS NULL AND c.`author` IS NOT NULL;

UPDATE `free_page`.`pg_page_version` v
JOIN `free_system`.`sys_user` u ON u.`username` = v.`operator` AND u.`deleted` = 0
SET v.`operator_id` = u.`id`
WHERE v.`operator_id` IS NULL AND v.`operator` IS NOT NULL;

UPDATE `free_page`.`pg_page_env` e
JOIN `free_system`.`sys_user` u ON u.`username` = e.`operator` AND u.`deleted` = 0
SET e.`operator_id` = u.`id`
WHERE e.`operator_id` IS NULL AND e.`operator` IS NOT NULL;

UPDATE `free_system`.`sys_log` l
JOIN `free_system`.`sys_user` u ON u.`username` = l.`operator` AND u.`deleted` = 0
SET l.`operator_id` = u.`id`
WHERE l.`operator_id` IS NULL AND l.`operator` IS NOT NULL;
