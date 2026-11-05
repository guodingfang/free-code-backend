package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.List;

@Data
@Schema(description = "Markdown 文档导入参数")
public class DocumentImportDTO {

    @Schema(description = "追加版本时传已有文档 ID；为空表示新建文档")
    private Long documentId;

    @NotBlank(message = "title 不能为空")
    @Schema(description = "文档标题", requiredMode = Schema.RequiredMode.REQUIRED)
    private String title;

    @Schema(description = "归属模块 ID；为空表示全局")
    private Long moduleId;

    @Schema(description = "文档类型：requirement / design / metric / other，缺省 other")
    private String docType;

    @Schema(description = "标签")
    private List<String> tags;

    @Schema(description = "密级：public / internal / confidential，缺省 internal")
    private String sensitivity;

    @NotBlank(message = "contentMd 不能为空")
    @Schema(description = "Markdown 原文", requiredMode = Schema.RequiredMode.REQUIRED)
    private String contentMd;
}
