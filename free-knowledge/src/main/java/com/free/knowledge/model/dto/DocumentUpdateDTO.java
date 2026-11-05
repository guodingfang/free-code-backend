package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

@Data
@Schema(description = "知识文档元数据更新参数（不更新正文）")
public class DocumentUpdateDTO {

    @NotNull(message = "id 不能为空")
    @Schema(description = "文档 ID", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long id;

    @Schema(description = "标题")
    private String title;

    @Schema(description = "归属模块 ID")
    private Long moduleId;

    @Schema(description = "文档类型：requirement / design / metric / other")
    private String docType;

    @Schema(description = "标签")
    private List<String> tags;

    @Schema(description = "密级：public / internal / confidential")
    private String sensitivity;

    @Schema(description = "状态：draft / active / archived")
    private String status;
}
