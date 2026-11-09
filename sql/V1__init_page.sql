-- =====================================================
-- free_page 库初始化脚本（幂等）
-- =====================================================

SET NAMES utf8mb4;
SET CHARACTER SET utf8mb4;

CREATE DATABASE IF NOT EXISTS `free_page` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE `free_page`;

-- 页面元数据表
CREATE TABLE IF NOT EXISTS `pg_page` (
    `id` BIGINT NOT NULL,
    `name` VARCHAR(100) NOT NULL,
    `description` VARCHAR(255) DEFAULT NULL,
    `status` VARCHAR(20) DEFAULT 'draft' COMMENT 'draft/published/offline',
    `version` INT DEFAULT 0,
    `author` VARCHAR(50) DEFAULT NULL,
    `preview_img` VARCHAR(500) DEFAULT NULL,
    `module_id` BIGINT DEFAULT NULL,
    `deleted` TINYINT DEFAULT 0 COMMENT '逻辑删除',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='页面元数据表';

-- 页面版本快照表
CREATE TABLE IF NOT EXISTS `pg_page_version` (
    `id` BIGINT NOT NULL,
    `page_id` BIGINT NOT NULL,
    `version` INT NOT NULL,
    `operator` VARCHAR(50) DEFAULT NULL,
    `remark` VARCHAR(255) DEFAULT NULL,
    `schema_ref` VARCHAR(100) DEFAULT NULL COMMENT 'MongoDB schema 快照 _id',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_page_version` (`page_id`, `version`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='页面版本快照表';

-- 页面环境部署指针：page + env → version（test / pre / prod）
CREATE TABLE IF NOT EXISTS `pg_page_env` (
    `id` BIGINT NOT NULL,
    `page_id` BIGINT NOT NULL,
    `env` VARCHAR(20) NOT NULL COMMENT '环境：test / pre / prod',
    `version` INT NOT NULL COMMENT '当前指向的版本号',
    `schema_ref` VARCHAR(100) DEFAULT NULL COMMENT 'MongoDB 快照 _id（冗余自 pg_page_version）',
    `operator` VARCHAR(50) DEFAULT NULL,
    `deployed_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_page_env` (`page_id`, `env`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='页面环境部署指针（page + env → version）';

-- 模板表
CREATE TABLE IF NOT EXISTS `pg_template` (
    `id` BIGINT NOT NULL,
    `name` VARCHAR(100) NOT NULL,
    `description` VARCHAR(255) DEFAULT NULL,
    `preview_img` VARCHAR(500) DEFAULT NULL,
    `author` VARCHAR(50) DEFAULT NULL,
    `schema_ref` VARCHAR(100) DEFAULT NULL COMMENT 'MongoDB schema _id',
    `deleted` TINYINT DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模板表';

-- 模块表
CREATE TABLE IF NOT EXISTS `pg_module` (
    `id` BIGINT NOT NULL,
    `code` VARCHAR(50) NOT NULL,
    `name` VARCHAR(100) NOT NULL,
    `description` VARCHAR(255) DEFAULT NULL,
    `status` TINYINT DEFAULT 1,
    `leader` VARCHAR(50) DEFAULT NULL,
    `icon` VARCHAR(100) DEFAULT NULL,
    `envs` JSON DEFAULT NULL,
    `style_set_ids` JSON DEFAULT NULL,
    `default_dict_scopes` JSON DEFAULT NULL,
    `interceptors` JSON DEFAULT NULL,
    `deleted` TINYINT DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_code` (`code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模块表';

-- 数据源表
CREATE TABLE IF NOT EXISTS `pg_data_source` (
    `id` BIGINT NOT NULL,
    `code` VARCHAR(50) DEFAULT NULL,
    `name` VARCHAR(100) NOT NULL,
    `status` TINYINT DEFAULT 1,
    `source_type` VARCHAR(20) DEFAULT NULL COMMENT 'api/static/expression',
    `url` VARCHAR(500) DEFAULT NULL,
    `method` VARCHAR(10) DEFAULT NULL,
    `headers` JSON DEFAULT NULL,
    `params` JSON DEFAULT NULL,
    `body` JSON DEFAULT NULL,
    `result` JSON DEFAULT NULL,
    `mock_data` JSON DEFAULT NULL,
    `interceptors` JSON DEFAULT NULL,
    `deleted` TINYINT DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    -- 与 V10 一致：函数唯一索引只约束未删除行，软删除后可重建同名 code
    UNIQUE KEY `uk_code_active` ((IF(`deleted` = 0, `code`, NULL)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='数据源表';

-- 模块变量表
CREATE TABLE IF NOT EXISTS `pg_variable` (
    `id` BIGINT NOT NULL,
    `code` VARCHAR(50) DEFAULT NULL,
    `name` VARCHAR(100) NOT NULL,
    `value_type` VARCHAR(20) DEFAULT NULL COMMENT 'string/number/boolean/object/array',
    `value` JSON DEFAULT NULL,
    `description` VARCHAR(255) DEFAULT NULL,
    `status` TINYINT DEFAULT 1,
    `deleted` TINYINT DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_code_active` ((IF(`deleted` = 0, `code`, NULL)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模块变量表';

-- 组件资产表
CREATE TABLE IF NOT EXISTS `pg_component` (
    `id` BIGINT NOT NULL,
    `code` VARCHAR(100) DEFAULT NULL,
    `name` VARCHAR(100) NOT NULL,
    `module_id` BIGINT DEFAULT NULL,
    `description` VARCHAR(255) DEFAULT NULL,
    `status` TINYINT DEFAULT 1,
    `visibility` VARCHAR(20) DEFAULT 'private' COMMENT 'public/private',
    `version` VARCHAR(20) DEFAULT NULL,
    `author` VARCHAR(50) DEFAULT NULL,
    `content_ref` VARCHAR(100) DEFAULT NULL COMMENT 'MongoDB content _id',
    `deleted` TINYINT DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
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
    `id` BIGINT NOT NULL,
    `dict_type` VARCHAR(50) NOT NULL,
    `dict_type_name` VARCHAR(100) DEFAULT NULL,
    `items` JSON DEFAULT NULL,
    `remark` VARCHAR(255) DEFAULT NULL,
    `deleted` TINYINT DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_dict_type_active` ((IF(`deleted` = 0, `dict_type`, NULL)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='字典表';

-- 模块-变量关联表（N:M）
CREATE TABLE IF NOT EXISTS `pg_module_variable` (
    `module_id` BIGINT NOT NULL,
    `variable_id` BIGINT NOT NULL,
    PRIMARY KEY (`module_id`, `variable_id`),
    KEY `idx_pg_module_variable_variable` (`variable_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模块-变量关联表';

-- 模块-数据源关联表（N:M）
CREATE TABLE IF NOT EXISTS `pg_module_data_source` (
    `module_id` BIGINT NOT NULL,
    `data_source_id` BIGINT NOT NULL,
    PRIMARY KEY (`module_id`, `data_source_id`),
    KEY `idx_pg_module_data_source_data_source` (`data_source_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模块-数据源关联表';

-- 模块-字典关联表（N:M）
CREATE TABLE IF NOT EXISTS `pg_module_dict` (
    `module_id` BIGINT NOT NULL,
    `dict_id` BIGINT NOT NULL,
    PRIMARY KEY (`module_id`, `dict_id`),
    KEY `idx_pg_module_dict_dict` (`dict_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模块-字典关联表';

-- 样式集表
CREATE TABLE IF NOT EXISTS `pg_style_set` (
    `id` BIGINT NOT NULL,
    `code` VARCHAR(50) NOT NULL,
    `name` VARCHAR(100) NOT NULL,
    `description` VARCHAR(255) DEFAULT NULL,
    `status` TINYINT DEFAULT 1,
    `tokens` JSON DEFAULT NULL,
    `deleted` TINYINT DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_code` (`code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='样式集表';
