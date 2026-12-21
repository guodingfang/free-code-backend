package com.free.page.model.vo;

import lombok.Builder;
import lombok.Data;

/**
 * 菜单里的一个页面。
 */
@Data
@Builder
public class PublishedMenuPageVO {

    private String id;
    private String name;
    /** 访问路径原文（保留大小写）；未配置为 null */
    private String path;
    /**
     * 菜单顺序：页面没有可用的排序字段时为 null，前端按返回顺序展示即可。
     * （当前 pg_page 没有 sort 列，后端按 path 升序、无路径最后返回。）
     */
    private Integer sort;
    /**
     * 页面 config.microApp.enabled；快照/工作副本配置缺失时为 null，
     * 前端按「尝试让子应用渲染」处理。
     */
    private Boolean microAppEnabled;
}
