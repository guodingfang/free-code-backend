-- =====================================================
-- free_system 库初始化脚本（幂等）
-- =====================================================

SET NAMES utf8mb4;
SET CHARACTER SET utf8mb4;

CREATE DATABASE IF NOT EXISTS `free_system` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE `free_system`;

-- 用户表
CREATE TABLE IF NOT EXISTS `sys_user` (
    `id` BIGINT NOT NULL,
    `username` VARCHAR(50) NOT NULL,
    `password` VARCHAR(100) NOT NULL,
    `nickname` VARCHAR(50) NOT NULL,
    `status` TINYINT DEFAULT 1 COMMENT '1启用 0停用',
    `deleted` TINYINT DEFAULT 0 COMMENT '逻辑删除',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_username` (`username`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户表';

-- 角色表
CREATE TABLE IF NOT EXISTS `sys_role` (
    `id` BIGINT NOT NULL,
    `code` VARCHAR(50) NOT NULL,
    `name` VARCHAR(50) NOT NULL,
    `description` VARCHAR(255) DEFAULT NULL,
    `is_builtin` TINYINT DEFAULT 0 COMMENT '内置角色不可删',
    `deleted` TINYINT DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_code` (`code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='角色表';

-- 用户-角色关联表
CREATE TABLE IF NOT EXISTS `sys_user_role` (
    `user_id` BIGINT NOT NULL,
    `role_id` BIGINT NOT NULL,
    PRIMARY KEY (`user_id`, `role_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户角色关联表';

-- 菜单/权限点表
CREATE TABLE IF NOT EXISTS `sys_menu` (
    `id` BIGINT NOT NULL,
    `parent_id` BIGINT DEFAULT 0 COMMENT '父菜单，0=根',
    `code` VARCHAR(50) NOT NULL COMMENT '权限码',
    `label` VARCHAR(50) NOT NULL,
    `icon` VARCHAR(100) DEFAULT NULL,
    `path` VARCHAR(200) DEFAULT NULL,
    `sort` INT DEFAULT 0,
    `visible` TINYINT DEFAULT 1,
    `type` VARCHAR(20) NOT NULL DEFAULT 'menu' COMMENT '类型：catalog 目录 / menu 菜单 / button 按钮',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_code` (`code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='菜单权限表';

-- 角色-菜单关联表
CREATE TABLE IF NOT EXISTS `sys_role_menu` (
    `role_id` BIGINT NOT NULL,
    `menu_id` BIGINT NOT NULL,
    PRIMARY KEY (`role_id`, `menu_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='角色菜单关联表';

-- 审计日志表
CREATE TABLE IF NOT EXISTS `sys_log` (
    `id` BIGINT NOT NULL,
    `operator` VARCHAR(50) DEFAULT NULL,
    `action` VARCHAR(50) DEFAULT NULL,
    `action_label` VARCHAR(100) DEFAULT NULL,
    `target_type` VARCHAR(50) DEFAULT NULL,
    `target_id` VARCHAR(64) DEFAULT NULL,
    `detail` VARCHAR(500) DEFAULT NULL,
    `ip` VARCHAR(50) DEFAULT NULL,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='审计日志表';

-- 系统设置表（单行）
CREATE TABLE IF NOT EXISTS `sys_settings` (
    `id` TINYINT NOT NULL DEFAULT 1,
    `site_name` VARCHAR(100) DEFAULT NULL,
    `logo` VARCHAR(500) DEFAULT NULL,
    `footer` VARCHAR(500) DEFAULT NULL,
    `enable_register` TINYINT DEFAULT 0,
    `enable_review` TINYINT DEFAULT 0,
    `theme` VARCHAR(20) DEFAULT NULL,
    `language` VARCHAR(20) DEFAULT NULL,
    `icp` VARCHAR(100) DEFAULT NULL,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='系统设置表';

-- 访问统计表
CREATE TABLE IF NOT EXISTS `stat_visit` (
    `date` DATE NOT NULL,
    `visits` INT DEFAULT 0,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='访问统计表';

-- ===== 种子数据 =====

-- 内置角色
INSERT IGNORE INTO `sys_role` (`id`, `code`, `name`, `description`, `is_builtin`) VALUES
(1, 'admin', '管理员', '系统管理员，拥有全部权限', 1),
(2, 'user', '普通用户', '普通用户', 1);

-- 内置菜单（type 与 V11 迁移后的语义一致：有子节点的目录为 catalog，其余为 menu）
INSERT IGNORE INTO `sys_menu` (`id`, `parent_id`, `code`, `label`, `icon`, `path`, `sort`, `visible`, `type`) VALUES
(1, 0, 'dashboard', '看板', 'Dashboard', '/dashboard', 1, 1, 'menu'),
(2, 0, 'pages', '页面管理', 'File', '/pages', 2, 1, 'menu'),
(3, 0, 'templates', '模板管理', 'Files', '/templates', 3, 1, 'menu'),
(4, 0, 'modules', '模块管理', 'Box', '/modules', 4, 1, 'menu'),
(5, 0, 'components', '组件管理', 'Component', '/components', 5, 1, 'menu'),
(6, 0, 'assets', '资产管理', 'Folder', '/assets', 6, 1, 'catalog'),
(7, 6, 'dataSources', '数据源', 'Connection', '/assets/dataSources', 1, 1, 'menu'),
(8, 6, 'variables', '变量', 'Coin', '/assets/variables', 2, 1, 'menu'),
(9, 6, 'dicts', '字典', 'Book', '/assets/dicts', 3, 1, 'menu'),
(10, 6, 'styleSets', '样式集', 'Brush', '/assets/styleSets', 4, 1, 'menu'),
(11, 0, 'users', '用户管理', 'User', '/system/users', 10, 1, 'menu'),
(12, 0, 'roles', '角色管理', 'UserGroup', '/system/roles', 11, 1, 'menu'),
(13, 0, 'menus', '菜单管理', 'Menu', '/system/menus', 12, 1, 'menu'),
(14, 0, 'logs', '操作日志', 'Document', '/system/logs', 20, 1, 'menu'),
(15, 0, 'settings', '系统设置', 'Setting', '/system/settings', 21, 1, 'menu');

-- admin 角色关联全部菜单
INSERT IGNORE INTO `sys_role_menu` (`role_id`, `menu_id`) VALUES
(1, 1), (1, 2), (1, 3), (1, 4), (1, 5), (1, 6), (1, 7), (1, 8), (1, 9), (1, 10),
(1, 11), (1, 12), (1, 13), (1, 14), (1, 15);

-- 默认管理员账号 admin/admin123（BCrypt 哈希）
INSERT IGNORE INTO `sys_user` (`id`, `username`, `password`, `nickname`, `status`) VALUES
(1, 'admin', '$2b$10$H3Vi0nhJdFbcOodAKtH4GeBzTE8l4zY7dAgV.Is0FKMxrR29xcQq.', '管理员', 1);

INSERT IGNORE INTO `sys_user_role` (`user_id`, `role_id`) VALUES (1, 1);

-- 默认系统设置
INSERT IGNORE INTO `sys_settings` (`id`, `site_name`, `theme`, `language`) VALUES
(1, 'Free Code 低代码平台', 'light', 'zh-CN');
