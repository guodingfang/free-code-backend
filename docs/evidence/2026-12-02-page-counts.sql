SELECT '--- free_page key counts ---' AS t;
SELECT CONCAT('pg_page(active)=',(SELECT COUNT(*) FROM pg_page WHERE deleted=0)) AS v
UNION ALL SELECT CONCAT('pg_page(deleted)=',(SELECT COUNT(*) FROM pg_page WHERE deleted=1))
UNION ALL SELECT CONCAT('pg_page_version=',(SELECT COUNT(*) FROM pg_page_version))
UNION ALL SELECT CONCAT('pg_page_env=',(SELECT COUNT(*) FROM pg_page_env))
UNION ALL SELECT CONCAT('pg_template=',(SELECT COUNT(*) FROM pg_template WHERE deleted=0))
UNION ALL SELECT CONCAT('pg_module=',(SELECT COUNT(*) FROM pg_module WHERE deleted=0))
UNION ALL SELECT CONCAT('pg_component=',(SELECT COUNT(*) FROM pg_component WHERE deleted=0))
UNION ALL SELECT CONCAT('pg_data_source=',(SELECT COUNT(*) FROM pg_data_source WHERE deleted=0))
UNION ALL SELECT CONCAT('pg_variable=',(SELECT COUNT(*) FROM pg_variable WHERE deleted=0))
UNION ALL SELECT CONCAT('pg_dict=',(SELECT COUNT(*) FROM pg_dict WHERE deleted=0))
UNION ALL SELECT CONCAT('pg_page_acl=',(SELECT COUNT(*) FROM pg_page_acl));
SELECT '--- page env/status ---' AS t;
SELECT CONCAT(env,' | ',COUNT(*)) AS v FROM pg_page_env GROUP BY env;
SELECT '--- page status ---' AS t;
SELECT CONCAT(status,' | ',COUNT(*)) AS v FROM pg_page WHERE deleted=0 GROUP BY status;
SELECT '--- free_system key counts ---' AS t;
SELECT CONCAT('sys_user=',(SELECT COUNT(*) FROM sys_user WHERE deleted=0)) AS v FROM DUAL
UNION ALL SELECT CONCAT('sys_role=',(SELECT COUNT(*) FROM sys_role WHERE deleted=0)) FROM DUAL
UNION ALL SELECT CONCAT('sys_menu=',(SELECT COUNT(*) FROM sys_menu)) FROM DUAL
UNION ALL SELECT CONCAT('sys_menu(button)=',(SELECT COUNT(*) FROM sys_menu WHERE type='button')) FROM DUAL
UNION ALL SELECT CONCAT('sys_log=',(SELECT COUNT(*) FROM sys_log)) FROM DUAL
UNION ALL SELECT CONCAT('stat_visit_days=',(SELECT COUNT(*) FROM stat_visit)) FROM DUAL;
