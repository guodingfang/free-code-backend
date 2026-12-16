-- =====================================================
-- V27: 页面物料库表（幂等）
--
-- 元数据在 MySQL free_page.pg_material；
-- 二进制在 free_page Mongo 的 GridFS bucket page_materials（由 grid_fs_id 定位）。
-- 与 AI 参考图（free_ai.ai_images / ai_images，7 天 TTL）完全隔离：
-- 物料永久保存，被 PageSchema 的 URL 引用。
--
-- 本脚本在全新数据卷上会早于 V1__init_page.sql 执行，因此先建库再建表；
-- V1__init_page.sql 也同步包含同一张表，保证全新/已有数据卷最终结构一致。
-- =====================================================

CREATE DATABASE IF NOT EXISTS `free_page` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE `free_page`;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS `pg_material` (
    `id` BIGINT NOT NULL COMMENT '主键（雪花 ID，应用侧生成）',
    `name` VARCHAR(100) NOT NULL COMMENT '物料展示名称',
    `type` VARCHAR(20) NOT NULL COMMENT '物料类型：image / icon / json / file',
    `filename` VARCHAR(255) DEFAULT NULL COMMENT '原始文件名（已去掉路径与控制字符）',
    `content_type` VARCHAR(100) NOT NULL COMMENT '按内容识别出的 MIME；通用文件固定 application/octet-stream',
    `size` BIGINT NOT NULL DEFAULT 0 COMMENT '字节数',
    `width` INT DEFAULT NULL COMMENT '位图宽（非位图为 NULL）',
    `height` INT DEFAULT NULL COMMENT '位图高（非位图为 NULL）',
    `sha256` CHAR(64) DEFAULT NULL COMMENT '文件内容 SHA-256',
    `grid_fs_id` VARCHAR(64) NOT NULL COMMENT 'GridFS bucket page_materials 中的文件 id',
    `asset_key` VARCHAR(64) NOT NULL COMMENT '对外资源随机 key（URL /api/materials/asset?key=），不可枚举',
    `uploader_id` BIGINT DEFAULT NULL COMMENT '上传人用户 id（逻辑引用 free_system.sys_user.id）',
    `uploader_name` VARCHAR(50) DEFAULT NULL COMMENT '上传人用户名快照',
    `deleted` TINYINT NOT NULL DEFAULT 0 COMMENT '软删除：0 正常 / 1 已删（已生成的资源 URL 仍可访问）',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_material_asset_key` (`asset_key`),
    KEY `idx_material_type` (`type`),
    KEY `idx_material_uploader` (`uploader_id`),
    KEY `idx_material_sha256` (`sha256`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='页面物料元数据（二进制在 Mongo GridFS bucket page_materials）';
