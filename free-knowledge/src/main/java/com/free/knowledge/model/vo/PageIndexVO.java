package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

@Data
@Schema(description = "页面逻辑索引")
public class PageIndexVO {

    private Long id;

    private Long pageId;

    private String pageName;

    private Long moduleId;

    private Integer publishedVersion;

    private String schemaHash;

    private String summary;

    private List<String> elementTypes;

    private List<String> apiCodes;

    private List<String> dictTypes;

    private List<String> variableCodes;

    private List<String> dataSourceCodes;

    private Integer componentCount;

    private LocalDateTime lastIndexedAt;
}
