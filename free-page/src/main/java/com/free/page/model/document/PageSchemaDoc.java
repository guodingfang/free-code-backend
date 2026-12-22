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
    /**
     * 页面级弹框 / 抽屉层（{@code PageSchema.overlays}）。
     * <p>
     * 与主页面 {@code elements} 平级，每层自带 {@code elements / elementsMap / config}。
     * 结构完全由前端定义，后端只做原样存取：不改字段名、不重排、不裁剪，也不理解层内组件树。
     */
    private Object overlays;
    /**
     * 页面级样式集（{@code PageSchema.styleSetIds}）。
     * <p>
     * 三态语义必须区分：{@code null} = 跟随模块；{@code []} = 显式不使用；非空 = 覆盖模块。
     * 所以这里不能用「空列表等价于 null」的写法。
     */
    private List<String> styleSetIds;
    /** 语义化版本号（1.0.x） */
    private String version;
    private LocalDateTime updatedAt;
}
