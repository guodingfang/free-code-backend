package com.free.page.service;

import com.free.page.model.vo.PublishedPageVO;

/**
 * 页面匿名聚合读接口。
 * <p>
 * 与 {@link PageBootstrapService} 分开：编辑器读工作副本且必须鉴权；
 * 公开接口默认只读发布快照，仅 {@code dev} 环境读取工作副本（用于未发布预览）。
 */
public interface PagePublicService {

    /**
     * 聚合一页对外渲染所需的数据。
     * env 缺省 prod：{@code dev} 始终读工作副本（未发布也可读）；
     * {@code test} / {@code pre} / {@code prod} 要求该环境已部署。
     * 页面不存在 / 未部署到该环境 / 快照缺失时抛业务异常（统一 1100）；
     * 模块与各资源失败只降级，不使整个接口失败。
     */
    PublishedPageVO published(Long pageId, String env);

    /**
     * 按「模块 slug + 访问路径」读取同一份聚合内容。
     * <p>
     * 与 {@link #published(Long, String)} 的唯一差别是入口：先用
     * {@code moduleSlug} 定位模块（不存在 1404），再按规范化路径反查页面
     * （没有 1405），之后流程完全一致——所以两种访问方式返回的内容逐字相同。
     *
     * @param moduleSlug 模块 URL 段（kebab），如 {@code new-energy-shaanxi}
     * @param path       访问路径原文，匹配时按规范化值比较（大小写不敏感）
     */
    PublishedPageVO publishedByPath(String moduleSlug, String path, String env);
}
