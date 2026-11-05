package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "指标字段映射：sourcePath 相对数据源 contract.responseData")
public class FieldMappingDTO {

    @Schema(description = "数据源返回字段路径，如 list[].amount、total", example = "list[].amount")
    private String sourcePath;

    @Schema(description = "指标字段 / 维度名，如 amount、month", example = "amount")
    private String metricField;

    @Schema(description = "可选转换表达式，P0 只透传不执行", example = "decimal(18,2)")
    private String transform;
}
