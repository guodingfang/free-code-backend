package com.free.page.model.vo;

import com.free.page.model.entity.PgStyleSet;
import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * 模块页面菜单（渲染器父应用左侧菜单）。
 * <p>
 * 只暴露页面名称与访问路径，不包含 schema / 接口 / 变量等任何页面内容。
 */
@Data
@Builder
public class PublishedMenuVO {

    private PublishedMenuModuleVO module;
    /**
     * 模块关联的样式集（含完整 tokens，含 {@code __mode}），按 {@code module.styleSetIds}
     * 的顺序返回；不含未关联到本模块的全量样式集。前端只用 enabled 项并据此排序。
     */
    private List<PgStyleSet> styleSets;
    private List<PublishedMenuPageVO> pages;
}
