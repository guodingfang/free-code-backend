-- =====================================================
-- free_page 库初始化脚本（幂等）
-- =====================================================

SET NAMES utf8mb4;
SET CHARACTER SET utf8mb4;

CREATE DATABASE IF NOT EXISTS `free_page` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE `free_page`;

-- 页面元数据表
CREATE TABLE IF NOT EXISTS `pg_page` (
    `id` BIGINT NOT NULL COMMENT '主键（雪花 ID，应用侧生成）',
    `name` VARCHAR(100) NOT NULL COMMENT '页面名',
    `description` VARCHAR(255) DEFAULT NULL COMMENT '页面说明',
    `status` VARCHAR(20) DEFAULT 'draft' COMMENT 'draft/published/offline',
    `version` VARCHAR(20) NOT NULL DEFAULT '1.0.0' COMMENT '当前版本号（语义化 1.0.x，对应 pg_page_version.version）；Schema 正文在 Mongo page_schemas',
    `author` VARCHAR(50) DEFAULT NULL COMMENT '创建人用户名（写入时快照）',
    `preview_img` VARCHAR(500) DEFAULT NULL COMMENT '预览图 URL',
    `module_id` BIGINT DEFAULT NULL COMMENT '所属模块 ID（pg_module.id），NULL = 未归属',
    `deleted` TINYINT DEFAULT 0 COMMENT '逻辑删除',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='页面元数据表';

-- 页面版本快照表
CREATE TABLE IF NOT EXISTS `pg_page_version` (
    `id` BIGINT NOT NULL COMMENT '主键（雪花 ID，应用侧生成）',
    `page_id` BIGINT NOT NULL COMMENT '页面 ID（pg_page.id）',
    `version` VARCHAR(20) NOT NULL COMMENT '版本号（语义化 1.0.x），与 page_id 联合唯一（uk_page_version）',
    `operator` VARCHAR(50) DEFAULT NULL COMMENT '操作人用户名（写入时快照）',
    `remark` VARCHAR(255) DEFAULT NULL COMMENT '版本备注',
    `schema_ref` VARCHAR(100) DEFAULT NULL COMMENT 'MongoDB schema 快照 _id',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间（即该版本的生成时间）',
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_page_version` (`page_id`, `version`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='页面版本快照表';

-- 页面环境部署指针：page + env → version（test / pre / prod）
CREATE TABLE IF NOT EXISTS `pg_page_env` (
    `id` BIGINT NOT NULL COMMENT '主键（雪花 ID，应用侧生成）',
    `page_id` BIGINT NOT NULL COMMENT '页面 ID（pg_page.id）',
    `env` VARCHAR(20) NOT NULL COMMENT '环境：test / pre / prod',
    `version` INT NOT NULL COMMENT '当前指向的版本号',
    `schema_ref` VARCHAR(100) DEFAULT NULL COMMENT 'MongoDB 快照 _id（冗余自 pg_page_version）',
    `operator` VARCHAR(50) DEFAULT NULL COMMENT '部署人用户名（写入时快照）',
    `deployed_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '部署到该环境的时间',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_page_env` (`page_id`, `env`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='页面环境部署指针（page + env → version）';

-- 模板表
CREATE TABLE IF NOT EXISTS `pg_template` (
    `id` BIGINT NOT NULL COMMENT '主键（雪花 ID，应用侧生成）',
    `name` VARCHAR(100) NOT NULL COMMENT '模板名',
    `description` VARCHAR(255) DEFAULT NULL COMMENT '模板说明',
    `preview_img` VARCHAR(500) DEFAULT NULL COMMENT '预览图 URL',
    `author` VARCHAR(50) DEFAULT NULL COMMENT '创建人用户名（写入时快照）',
    `schema_ref` VARCHAR(100) DEFAULT NULL COMMENT 'MongoDB schema _id',
    `deleted` TINYINT DEFAULT 0 COMMENT '软删除：0 正常 / 1 已删',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模板表';

-- 模块表
CREATE TABLE IF NOT EXISTS `pg_module` (
    `id` BIGINT NOT NULL COMMENT '主键（雪花 ID，应用侧生成）',
    `code` VARCHAR(50) NOT NULL COMMENT '模块编码，唯一（uk_code）',
    `name` VARCHAR(100) NOT NULL COMMENT '模块名',
    `description` VARCHAR(255) DEFAULT NULL COMMENT '模块说明',
    `status` TINYINT DEFAULT 1 COMMENT '状态：1 启用 / 0 停用',
    `leader` VARCHAR(50) DEFAULT NULL COMMENT '模块负责人',
    `icon` VARCHAR(100) DEFAULT NULL COMMENT '模块图标：图标名或 URL',
    `envs` JSON DEFAULT NULL COMMENT '该模块拥有的环境列表（JSON）',
    `style_set_ids` JSON DEFAULT NULL COMMENT '绑定的样式集 ID 数组（JSON）',
    `default_dict_scopes` JSON DEFAULT NULL COMMENT '默认字典作用域（JSON）',
    `interceptors` JSON DEFAULT NULL COMMENT '模块级拦截器配置（JSON）',
    `extensions` JSON DEFAULT NULL COMMENT '已启用的可选扩展能力 id 数组（JSON；空/缺省表示未启用）',
    `extension_configs` JSON DEFAULT NULL COMMENT '模块级扩展能力默认配置（JSON 对象；按能力 id 索引，空/缺省表示未配置）',
    `deleted` TINYINT DEFAULT 0 COMMENT '软删除：0 正常 / 1 已删',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_code` (`code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模块表';

-- 数据源表
CREATE TABLE IF NOT EXISTS `pg_data_source` (
    `id` BIGINT NOT NULL COMMENT '主键（雪花 ID，应用侧生成）',
    `code` VARCHAR(50) DEFAULT NULL COMMENT '数据源编码（软删唯一），页面与指标通过它引用',
    `name` VARCHAR(100) NOT NULL COMMENT '数据源名',
    `status` TINYINT DEFAULT 1 COMMENT '状态：1 启用 / 0 停用',
    `source_type` VARCHAR(20) DEFAULT NULL COMMENT 'api/static/expression',
    `url` VARCHAR(500) DEFAULT NULL COMMENT '请求地址（source_type=api 时必填）',
    `method` VARCHAR(10) DEFAULT NULL COMMENT 'HTTP 方法：GET / POST',
    `headers` JSON DEFAULT NULL COMMENT '请求头（JSON 对象）',
    `params` JSON DEFAULT NULL COMMENT '查询参数（JSON 对象）',
    `body` JSON DEFAULT NULL COMMENT '请求体（JSON）',
    `result` JSON DEFAULT NULL COMMENT '响应样例（JSON），字段映射以它为参照',
    `mock_data` JSON DEFAULT NULL COMMENT 'Mock 数据，接口未就绪时供编辑器预览',
    `interceptors` JSON DEFAULT NULL COMMENT '请求 / 响应拦截器配置（JSON）',
    `deleted` TINYINT DEFAULT 0 COMMENT '软删除：0 正常 / 1 已删',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    -- 与 V10 一致：函数唯一索引只约束未删除行，软删除后可重建同名 code
    UNIQUE KEY `uk_code_active` ((IF(`deleted` = 0, `code`, NULL)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='数据源表';

-- 模块变量表
CREATE TABLE IF NOT EXISTS `pg_variable` (
    `id` BIGINT NOT NULL COMMENT '主键（雪花 ID，应用侧生成）',
    `code` VARCHAR(50) DEFAULT NULL COMMENT '变量编码（软删唯一），页面通过 {{ vars.code }} 引用',
    `name` VARCHAR(100) NOT NULL COMMENT '变量名',
    `value_type` VARCHAR(20) DEFAULT NULL COMMENT 'string/number/boolean/object/array',
    `value` JSON DEFAULT NULL COMMENT '默认值（JSON，类型由 value_type 决定）',
    `description` VARCHAR(255) DEFAULT NULL COMMENT '变量说明',
    `status` TINYINT DEFAULT 1 COMMENT '状态：1 启用 / 0 停用',
    `deleted` TINYINT DEFAULT 0 COMMENT '软删除：0 正常 / 1 已删',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_code_active` ((IF(`deleted` = 0, `code`, NULL)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模块变量表';

-- 组件资产表
CREATE TABLE IF NOT EXISTS `pg_component` (
    `id` BIGINT NOT NULL COMMENT '主键（雪花 ID，应用侧生成）',
    `code` VARCHAR(100) DEFAULT NULL COMMENT '组件编码（软删唯一），对应 PageSchema 的 element.type',
    `name` VARCHAR(100) NOT NULL COMMENT '组件名，编辑器面板显示',
    `module_id` BIGINT DEFAULT NULL,
    `description` VARCHAR(255) DEFAULT NULL COMMENT '组件说明（平台侧多为空，AI 靠 rq_component_capability 的语义描述）',
    `status` TINYINT DEFAULT 1 COMMENT '状态：1 启用 / 0 停用',
    `visibility` VARCHAR(20) DEFAULT 'private' COMMENT 'public/private',
    `version` VARCHAR(20) DEFAULT NULL COMMENT '组件版本号（字符串，如 1.0）',
    `author` VARCHAR(50) DEFAULT NULL COMMENT '创建人用户名（写入时快照）',
    `content_ref` VARCHAR(100) DEFAULT NULL COMMENT 'MongoDB content _id',
    `deleted` TINYINT DEFAULT 0 COMMENT '软删除：0 正常 / 1 已删',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='组件资产表';

-- 组件配置表
CREATE TABLE IF NOT EXISTS `pg_component_config` (
    `id` BIGINT NOT NULL,
    `type` VARCHAR(100) NOT NULL COMMENT '组件 type',
    `source` VARCHAR(20) DEFAULT NULL COMMENT 'system/custom',
    `name` VARCHAR(100) DEFAULT NULL,
    `group_name` VARCHAR(50) DEFAULT NULL,
    `sort` INT DEFAULT 0,
    `disabled` TINYINT DEFAULT 0,
    `child_types` JSON DEFAULT NULL,
    `default_config` JSON DEFAULT NULL,
    `deleted` TINYINT DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_type` (`type`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='组件配置表';

-- 字典表
CREATE TABLE IF NOT EXISTS `pg_dict` (
    `id` BIGINT NOT NULL COMMENT '主键（雪花 ID，应用侧生成）',
    `dict_type` VARCHAR(50) NOT NULL COMMENT '字典类型编码（软删唯一），页面通过 config.api.dictType 引用',
    `dict_type_name` VARCHAR(100) DEFAULT NULL COMMENT '字典类型显示名',
    `items` JSON DEFAULT NULL COMMENT '字典项数组（JSON）：[{label, value}]',
    `remark` VARCHAR(255) DEFAULT NULL COMMENT '备注',
    `deleted` TINYINT DEFAULT 0 COMMENT '软删除：0 正常 / 1 已删',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_dict_type_active` ((IF(`deleted` = 0, `dict_type`, NULL)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='字典表';

-- 模块-变量关联表（N:M）
CREATE TABLE IF NOT EXISTS `pg_module_variable` (
    `module_id` BIGINT NOT NULL COMMENT '模块 ID（pg_module.id）',
    `variable_id` BIGINT NOT NULL COMMENT '变量 ID（pg_variable.id）：模块的可用范围',
    PRIMARY KEY (`module_id`, `variable_id`),
    KEY `idx_pg_module_variable_variable` (`variable_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模块-变量关联表';

-- 模块-数据源关联表（N:M）
CREATE TABLE IF NOT EXISTS `pg_module_data_source` (
    `module_id` BIGINT NOT NULL COMMENT '模块 ID（pg_module.id）',
    `data_source_id` BIGINT NOT NULL COMMENT '数据源 ID（pg_data_source.id）：模块的可用范围，AI 生成时只能引用这些',
    PRIMARY KEY (`module_id`, `data_source_id`),
    KEY `idx_pg_module_data_source_data_source` (`data_source_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模块-数据源关联表';

-- 模块-字典关联表（N:M）
CREATE TABLE IF NOT EXISTS `pg_module_dict` (
    `module_id` BIGINT NOT NULL COMMENT '模块 ID（pg_module.id）',
    `dict_id` BIGINT NOT NULL COMMENT '字典 ID（pg_dict.id）：模块的可用范围',
    PRIMARY KEY (`module_id`, `dict_id`),
    KEY `idx_pg_module_dict_dict` (`dict_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模块-字典关联表';

-- 样式集表
CREATE TABLE IF NOT EXISTS `pg_style_set` (
    `id` BIGINT NOT NULL COMMENT '主键（雪花 ID，应用侧生成）',
    `code` VARCHAR(50) NOT NULL COMMENT '样式集编码，唯一，页面 / 模块通过它引用',
    `name` VARCHAR(100) NOT NULL COMMENT '样式集名',
    `description` VARCHAR(255) DEFAULT NULL COMMENT '样式集说明',
    `status` TINYINT DEFAULT 1 COMMENT '状态：1 启用 / 0 停用',
    `tokens` JSON DEFAULT NULL COMMENT '设计令牌（JSON）：颜色 / 间距 / 字号',
    `deleted` TINYINT DEFAULT 0 COMMENT '软删除：0 正常 / 1 已删',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_code` (`code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='样式集表';

-- 物料空间表（一级容器；默认空间由启动时自动创建并回填历史物料）
CREATE TABLE IF NOT EXISTS `pg_material_space` (
    `id` BIGINT NOT NULL COMMENT '主键（雪花 ID，应用侧生成）',
    `code` VARCHAR(50) NOT NULL COMMENT '空间编码（软删唯一），缺省自动生成',
    `name` VARCHAR(100) NOT NULL COMMENT '空间名称',
    `description` VARCHAR(255) DEFAULT NULL COMMENT '空间说明',
    `owner_id` BIGINT DEFAULT NULL COMMENT '空间所有者用户 id（默认空间为 0/system）',
    `owner_name` VARCHAR(50) DEFAULT NULL COMMENT '所有者用户名快照',
    `is_default` TINYINT NOT NULL DEFAULT 0 COMMENT '是否默认空间：1 是 / 0 否（不可删除）',
    `sort` INT NOT NULL DEFAULT 0 COMMENT '排序（升序）',
    `module_id` BIGINT DEFAULT NULL COMMENT '绑定的模块 ID（NULL=共享；默认空间恒为 NULL）',
    `deleted` TINYINT NOT NULL DEFAULT 0 COMMENT '软删除：0 正常 / 1 已删',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_material_space_module` (`module_id`),
    UNIQUE KEY `uk_material_space_code_active` ((IF(`deleted` = 0, `code`, NULL)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='物料空间（一级容器）';

-- 页面物料表（二进制在 Mongo GridFS bucket page_materials；与 AI 参考图 ai_images 隔离）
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
    `space_id` BIGINT NOT NULL DEFAULT 0 COMMENT '所属空间 ID（pg_material_space.id；0 表示待回填到默认空间）',
    `tags` JSON DEFAULT NULL COMMENT '标签数组（JSON）：["新能源","深色"]，最多 10 个',
    `deleted` TINYINT NOT NULL DEFAULT 0 COMMENT '软删除：0 正常 / 1 已删（已生成的资源 URL 仍可访问）',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_material_asset_key` (`asset_key`),
    KEY `idx_material_type` (`type`),
    KEY `idx_material_uploader` (`uploader_id`),
    KEY `idx_material_sha256` (`sha256`),
    KEY `idx_material_space` (`space_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='页面物料元数据（二进制在 Mongo GridFS bucket page_materials）';
