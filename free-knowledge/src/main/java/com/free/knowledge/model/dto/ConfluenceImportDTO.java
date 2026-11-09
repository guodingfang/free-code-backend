package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

@Data
@Schema(description = "Confluence 单页导入参数")
public class ConfluenceImportDTO {

    @Schema(description = "页面 URL，与 pageId 二选一")
    private String pageUrl;

    @Schema(description = "页面 ID，纯数字")
    private String pageId;

    private Long moduleId;

    private String docType;

    private List<String> tags;

    private String sensitivity;
}
