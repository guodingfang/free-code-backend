package com.free.page.model.vo;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 模块视图对象
 */
@Data
@Builder
public class ModuleVO {

    private String id;
    private String code;
    /** URL 段（kebab），页面地址 /<slug>/<path> */
    private String slug;
    private String name;
    private String description;
    private Integer status;
    private String leader;
    private String icon;
    private Map<String, Object> envs;
    private List<Long> styleSetIds;
    private Map<String, Object> defaultDictScopes;
    private Object interceptors;
    /**
     * 关联的物料空间 ID（字符串形式，避免 JS 精度丢失）。
     * <p>
     * 一个空间只属于一个模块（{@code pg_material_space.module_id} 单值），
     * 所以「一个模块关联多个空间」由多条空间记录指向同一模块实现；默认空间不参与。
     */
    private List<String> materialSpaceIds;
    /**
     * 已启用的扩展能力 id 列表（如 {@code date-switch}）；无能力时为 {@code []}。
     * <p>
     * 不校验能力是否已安装：旧数据 / 未安装的能力原样返回，由前端忽略。
     */
    private List<String> extensions;
    /**
     * 模块级扩展能力默认配置（按能力 id 索引，原样返回）；无配置时为 {@code {}}。
     */
    private Map<String, Object> extensionConfigs;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
