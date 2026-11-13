-- V19: seed real newEnergyShaanxi home metrics
INSERT IGNORE INTO `rq_metric`
(`id`, `code`, `name`, `definition`, `unit`, `calc_mode`, `granularity`, `status`)
VALUES
(930000000000000001, 'NE_YEAR_REVENUE', '年度累计收益', '陕西新能源首页年度累计收益', '万元', 'remote', 'year', 'active'),
(930000000000000002, 'NE_MONTH_REVENUE', '本月累计收益', '陕西新能源首页本月累计收益', '万元', 'remote', 'month', 'active'),
(930000000000000003, 'NE_MONTH_ELECTRIC', '本月累计发电量', '陕西新能源首页本月累计发电量', 'MWh', 'remote', 'month', 'active'),
(930000000000000004, 'NE_MONTH_PRICE', '本月累计加权均价', '陕西新能源首页本月累计加权均价', '元/MWh', 'remote', 'month', 'active');
