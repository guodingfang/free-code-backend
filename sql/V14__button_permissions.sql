-- 按钮级权限点（sys_menu.type=button）
-- 管理员默认全部授予；其他角色由管理端按需勾选。
INSERT IGNORE INTO `sys_menu` (`id`, `parent_id`, `code`, `label`, `icon`, `path`, `sort`, `visible`, `type`) VALUES
(920000000000000001, 2, 'page:create',  '新建页面', NULL, NULL, 101, 0, 'button'),
(920000000000000002, 2, 'page:update',  '编辑页面', NULL, NULL, 102, 0, 'button'),
(920000000000000003, 2, 'page:publish', '发布页面', NULL, NULL, 103, 0, 'button'),
(920000000000000004, 2, 'page:delete',  '删除页面', NULL, NULL, 104, 0, 'button'),
(920000000000000005, 2, 'page:acl',     '页面权限', NULL, NULL, 105, 0, 'button'),
(920000000000000006, 2, 'page:rollback','回滚页面', NULL, NULL, 106, 0, 'button'),
(920000000000000007, 2118186969765416962, 'knowledge:doc:upload', '上传文档', NULL, NULL, 201, 0, 'button'),
(920000000000000008, 2118186969765416962, 'knowledge:doc:delete', '删除文档', NULL, NULL, 202, 0, 'button'),
(920000000000000009, 2118186969765416962, 'knowledge:doc:acl',    '文档权限', NULL, NULL, 203, 0, 'button'),
(920000000000000010, 2118186970298093570, 'knowledge:metric:manage', '指标管理', NULL, NULL, 301, 0, 'button'),
(920000000000000011, 2118186969765416962, 'knowledge:doc:update', '编辑文档', NULL, NULL, 204, 0, 'button');

INSERT IGNORE INTO `sys_role_menu` (`role_id`, `menu_id`) VALUES
(1, 920000000000000001),
(1, 920000000000000002),
(1, 920000000000000003),
(1, 920000000000000004),
(1, 920000000000000005),
(1, 920000000000000006),
(1, 920000000000000007),
(1, 920000000000000008),
(1, 920000000000000009),
(1, 920000000000000010),
(1, 920000000000000011);
