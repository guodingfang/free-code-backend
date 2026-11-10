package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * 参考页面（内部给 free-ai 用）。
 * <p>
 * 只包含“怎么写页面”的骨架：API、字典、变量、元素摘要、元素绑定；
 * 不包含 headers / interceptors / mockData / props / style 等敏感或大字段。
 */
@Data
@Schema(description = "参考页面")
public class PageReferenceVO {

    private Long pageId;

    private String pageName;

    private Integer version;

    private String schemaHash;

    private String summary;

    private List<Map<String, Object>> apis;

    private List<Map<String, Object>> dicts;

    private List<Map<String, Object>> variables;

    private List<Map<String, Object>> elements;

    private List<Map<String, Object>> bindings;
}
