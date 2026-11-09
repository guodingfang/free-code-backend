package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "知识文档列表查询参数")
public class DocumentListDTO {

    @Schema(description = "页码", example = "1")
    private Integer page;

    @Schema(description = "每页条数", example = "10")
    private Integer pageSize;

    @Schema(description = "标题关键词")
    private String keyword;

    @Schema(description = "文档类型：requirement / design / metric / other")
    private String docType;

    @Schema(description = "归属模块 ID")
    private Long moduleId;

    @Schema(description = "状态：draft / active / archived")
    private String status;

    @Schema(description = "来源：manual / api / upload / confluence；不传表示全部")
    private String sourceType;

    @Schema(description = "密级：public / internal / confidential")
    private String sensitivity;

    @Schema(description = "单个标签精确匹配；多标签请分多次查询")
    private String tag;

    @Schema(description = "按负责人筛选")
    private Long ownerId;
}
