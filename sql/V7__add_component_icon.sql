-- =====================================================
-- V7: pg_component 增加 icon（组件面板图标）
--
-- 只新增可空列，不改动既有字段与数据；存量组件 icon 为 NULL，
-- 前端按组件 code / 默认图标兜底即可。
-- =====================================================

-- 容器内 mysql 客户端默认 character_set_client=latin1，不加这行中文注释会被双重编码成乱码
SET NAMES utf8mb4;

ALTER TABLE `free_page`.`pg_component`
    ADD COLUMN `icon` VARCHAR(255) DEFAULT NULL
        COMMENT '组件图标：图标名或 URL，供编辑器组件面板展示' AFTER `group_name`;
