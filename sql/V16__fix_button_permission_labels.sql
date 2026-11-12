-- V16: repair double-encoded labels of button permissions.
-- Labels are written as UTF-8 hex so the migration does not depend on mysql client charset.

UPDATE `sys_menu` SET `label` = CONVERT(0xE696B0E5BBBAE9A1B5E99DA2 USING utf8mb4) WHERE `id` = 920000000000000001 AND `code` = 'page:create';
UPDATE `sys_menu` SET `label` = CONVERT(0xE7BC96E8BE91E9A1B5E99DA2 USING utf8mb4) WHERE `id` = 920000000000000002 AND `code` = 'page:update';
UPDATE `sys_menu` SET `label` = CONVERT(0xE58F91E5B883E9A1B5E99DA2 USING utf8mb4) WHERE `id` = 920000000000000003 AND `code` = 'page:publish';
UPDATE `sys_menu` SET `label` = CONVERT(0xE588A0E999A4E9A1B5E99DA2 USING utf8mb4) WHERE `id` = 920000000000000004 AND `code` = 'page:delete';
UPDATE `sys_menu` SET `label` = CONVERT(0xE9A1B5E99DA2E69D83E99990 USING utf8mb4) WHERE `id` = 920000000000000005 AND `code` = 'page:acl';
UPDATE `sys_menu` SET `label` = CONVERT(0xE59B9EE6BB9AE9A1B5E99DA2 USING utf8mb4) WHERE `id` = 920000000000000006 AND `code` = 'page:rollback';
UPDATE `sys_menu` SET `label` = CONVERT(0xE4B88AE4BCA0E69687E6A1A3 USING utf8mb4) WHERE `id` = 920000000000000007 AND `code` = 'knowledge:doc:upload';
UPDATE `sys_menu` SET `label` = CONVERT(0xE588A0E999A4E69687E6A1A3 USING utf8mb4) WHERE `id` = 920000000000000008 AND `code` = 'knowledge:doc:delete';
UPDATE `sys_menu` SET `label` = CONVERT(0xE69687E6A1A3E69D83E99990 USING utf8mb4) WHERE `id` = 920000000000000009 AND `code` = 'knowledge:doc:acl';
UPDATE `sys_menu` SET `label` = CONVERT(0xE68C87E6A087E7AEA1E79086 USING utf8mb4) WHERE `id` = 920000000000000010 AND `code` = 'knowledge:metric:manage';
UPDATE `sys_menu` SET `label` = CONVERT(0xE7BC96E8BE91E69687E6A1A3 USING utf8mb4) WHERE `id` = 920000000000000011 AND `code` = 'knowledge:doc:update';

