package com.free.page.model.vo;

import com.free.page.model.entity.PgStyleSet;
import lombok.Builder;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * 已发布页面匿名聚合视图。
 * <p>
 * page 是发布快照（结构与 GET /api/pages/detail 同形，内容不可变）；
 * module / styleSets / dicts / variables / dataSources 是模块级实时数据，
 * 不随发布版本冻结，资源变更立即对外生效。
 */
@Data
@Builder
public class PublishedPageVO {

    /** 发布快照 + 当前页面元数据（pageName / moduleId / version） */
    private Map<String, Object> page;

    /** 页面归属模块；未关联或模块已删除时为 null */
    private PublicModuleVO module;

    /** 模块样式集，按 module.styleSetIds 顺序 */
    private List<PgStyleSet> styleSets;

    /** 模块级字典（实时数据） */
    private List<PublicDictVO> dicts;

    /** 模块级变量，仅 status=1 */
    private List<PublicVariableVO> variables;

    /** 模块级数据源，仅 status=1；headers / interceptors 已脱敏 */
    private List<PublicDataSourceVO> dataSources;
}
