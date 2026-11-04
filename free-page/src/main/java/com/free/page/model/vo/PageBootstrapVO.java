package com.free.page.model.vo;

import com.free.page.model.entity.PgStyleSet;
import lombok.Builder;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * 编辑器启动聚合数据。
 * <p>
 * 各字段分别与对应单接口的返回值保持一致：
 * page = GET /api/pages/detail，module = GET /api/modules/detail，
 * styleSets = POST /api/styleSets/list，componentConfigs = ComponentConfigService.list()
 * （组件面板投影，组件管理走 /api/components/*），settings = GET /api/system。
 */
@Data
@Builder
public class PageBootstrapVO {

    /** 页面工作副本，直接复用 GET /api/pages/detail 的扁平结构 */
    private Map<String, Object> page;

    /** 页面归属模块；未关联或模块已删除时为 null */
    private ModuleVO module;

    /** 按 module.styleSetIds 的顺序返回，缺失的 id 跳过 */
    private List<PgStyleSet> styleSets;

    /** 组件面板视图（来自 pg_component + Mongo 描述符），供编辑器渲染组件列表 */
    private List<ComponentConfigVO> componentConfigs;

    /** 与 GET /api/system 的 data 一致；读取失败时为 null */
    private Map<String, Object> settings;
}
