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
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
