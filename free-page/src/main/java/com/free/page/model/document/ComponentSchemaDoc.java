package com.free.page.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * system / business 组件的描述符（MongoDB）。
 * <p>
 * schema 整份对应前端组件目录里的 *Schema.ts 默认导出：
 * <pre>{ attrs: [...], config: { props, style }, events: [...], slots: [...] }</pre>
 * 后端不解析该结构，pg_component.schema_ref 只保存本文档 id。
 * composite 组件不使用本集合，其组合结构存 {@link ComponentContentDoc}。
 */
@Data
@Document("component_schemas")
@CompoundIndex(name = "uk_component_id", def = "{'componentId': 1}", unique = true)
public class ComponentSchemaDoc {

    @Id
    private String id;

    private String componentId;

    /** 前端 *Schema.ts 的默认导出，原样存储 */
    private Map<String, Object> schema;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
