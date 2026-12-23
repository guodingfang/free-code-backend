package com.free.page.model.vo;

import lombok.Builder;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * 公开模块视图。
 * <p>
 * 已剔除内部字段：description / leader / defaultDictScopes / createdAt / updatedAt。
 * <ul>
 *   <li>{@code envs}：只包含请求 {@code env} 对应的那一个配置对象（严格匹配，缺失为 {@code {}}），
 *       不再返回按环境分组的完整 Map；</li>
 *   <li>{@code interceptors}：{@code valueByEnv[env]} 已解析进 {@code value} 并删除 {@code valueByEnv}；
 *       所有拦截器条目（包括 token 等敏感请求头）原样保留，不做丢弃。</li>
 * </ul>
 */
@Data
@Builder
public class PublicModuleVO {

    private String id;
    private String code;
    /** URL 段（kebab），渲染器拼页面地址时用它而不是 code */
    private String slug;
    private String name;
    private Integer status;
    private String icon;
    private Map<String, Object> envs;
    private List<Long> styleSetIds;
    private Object interceptors;
    /** 已启用的扩展能力 id 列表；无能力时为 [] */
    private List<String> extensions;
    /** 模块级扩展能力默认配置（按能力 id 索引）；无配置时为 {} */
    private Map<String, Object> extensionConfigs;
}
