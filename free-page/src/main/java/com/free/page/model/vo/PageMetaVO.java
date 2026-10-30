package com.free.page.model.vo;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 页面元数据视图对象（对齐前端 PageMeta）
 */
@Data
@Builder
public class PageMetaVO {

    private String id;
    private String name;
    private String description;
    private String status;
    private Integer version;
    private String author;
    private String previewImg;
    private String moduleId;
    private String moduleName;
    private Integer deleted;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
