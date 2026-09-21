package com.free.page.model.vo;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * 模板视图对象
 */
@Data
@Builder
public class TemplateVO {

    private String id;
    private String name;
    private String description;
    private String previewImg;
    private String author;
    private Map<String, Object> schema;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
