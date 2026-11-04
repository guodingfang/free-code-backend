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
    /** 创建者用户 ID（字符串化，前端按字符串处理） */
    private String authorId;
    private String author;
    private Map<String, Object> schema;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
