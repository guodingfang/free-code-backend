package com.free.page.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Map;

/**
 * 自定义组件子树（MongoDB）
 */
@Data
@Document("component_contents")
public class ComponentContentDoc {

    @Id
    private String id;
    private String componentId;
    private Map<String, Object> content;
}
