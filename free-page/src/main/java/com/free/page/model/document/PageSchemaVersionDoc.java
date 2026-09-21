package com.free.page.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * 页面 Schema 版本快照（MongoDB）
 */
@Data
@Document("page_schema_versions")
public class PageSchemaVersionDoc {

    @Id
    private String id;
    private String pageId;
    private Integer version;
    private Map<String, Object> schema;
    private String operator;
    private String remark;
    private LocalDateTime createdAt;
}
