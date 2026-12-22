package com.free.knowledge.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 页面逻辑快照（Mongo rq_page_logic）。
 * <p>
 * 只保留检索 / 规划需要的结构信息，不复制整份 PageSchema 的 props；
 * 唯一性由 (pageId, version, schemaHash) 保证，由服务层 upsert。
 */
@Data
@Document("rq_page_logic")
public class PageLogicDoc {

    @Id
    private String id;

    private Long pageId;

    /** 页面语义化版本号（1.0.x） */
    private String version;

    private String schemaHash;

    private String summary;

    /** [{id,type,parentId,api}] */
    private List<Map<String, Object>> elements;

    private Map<String, Object> apis;

    /** 原始 dicts（对象或数组，结构由前端定义） */
    private Object dicts;

    /** 原始 variables（对象或数组） */
    private Object variables;

    /** 元素级数据绑定：[{elementId, api, dataSourceCode, dictTypes, variableCodes}] */
    private List<Map<String, Object>> bindings;

    private Object events;

    private LocalDateTime extractedAt;
}
