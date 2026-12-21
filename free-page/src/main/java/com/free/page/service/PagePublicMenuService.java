package com.free.page.service;

import com.free.page.model.vo.PublishedMenuVO;

/**
 * 模块页面菜单：渲染器父应用左侧菜单用。
 * <p>
 * 只返回该模块的页面元信息（id / name / path / microAppEnabled），返回结构与
 * {@code GET /api/pages/published} 的环境语义一致；**不返回**任何页面 schema / 接口 / 变量。
 */
public interface PagePublicMenuService {

    /**
     * 列出模块在指定环境下的页面菜单。
     * <p>
     * 环境：缺省 prod；prod 为已部署页面（匿名可读）；dev 为工作副本（未发布也算）；
     * test / pre 为对应环境有部署指针的页面；dev/test/pre 需要登录。
     * 模块不存在 → 1404。
     */
    PublishedMenuVO menu(String moduleSlug, String env);
}
