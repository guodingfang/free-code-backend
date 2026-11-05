package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.List;

@Data
@Schema(description = "新建指标")
public class MetricCreateDTO {

    @NotBlank(message = "code 不能为空")
    @Schema(description = "指标编码，统一转大写，创建后不可改", requiredMode = Schema.RequiredMode.REQUIRED)
    private String code;

    @NotBlank(message = "name 不能为空")
    @Schema(description = "指标名称", requiredMode = Schema.RequiredMode.REQUIRED)
    private String name;

    @Schema(description = "口径描述")
    private String definition;

    @Schema(description = "单位，如 MWh / 元/MWh / %")
    private String unit;

    @Schema(description = "计算方式：remote（缺省）/ local / metric_service")
    private String calcMode;

    @Schema(description = "公式文本或外部引用；P0 不执行")
    private String formulaRef;

    @Schema(description = "粒度：day / month / year")
    private String granularity;

    @Schema(description = "维度列表")
    private List<String> dimensions;

    @Schema(description = "归属模块 ID")
    private Long moduleId;

    @Schema(description = "状态：active（缺省）/ archived")
    private String status;
}
