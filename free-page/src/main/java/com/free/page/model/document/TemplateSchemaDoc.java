package com.free.page.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Map;

/**
 * 模板 Schema（MongoDB）
 */
@Data
@Document("templates")
public class TemplateSchemaDoc {

    @Id
    private String id;
    private String templateId;
    private Map<String, Object> schema;
}
