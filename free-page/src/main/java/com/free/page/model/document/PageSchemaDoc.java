package com.free.page.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 页面 Schema 主档（MongoDB）
 */
@Data
@Document("page_schemas")
public class PageSchemaDoc {

    @Id
    private String id;
    private String pageId;
    private String pageName;
    private String moduleId;
    private Map<String, Object> config;
    private List<Map<String, Object>> events;
    private Map<String, Object> apis;
    private List<Map<String, Object>> variables;
    private List<Map<String, Object>> elements;
    private Map<String, Object> elementsMap;
    /** 页面字典；结构由前端 PageSchema 定义，按提交的原始 JSON 存取 */
    private Object dicts;
    private Integer version;
    private LocalDateTime updatedAt;
}
