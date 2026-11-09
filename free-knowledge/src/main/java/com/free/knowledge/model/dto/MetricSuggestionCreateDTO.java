package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

/**
 * 一键创建指标：默认值全部来自候选，允许覆盖编码 / 名称 / 单位 / 口径。
 */
@Data
@Schema(description = "由候选创建指标")
public class MetricSuggestionCreateDTO {

    @NotNull(message = "id 不能为空")
    @Schema(description = "候选 ID", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long id;

    @Schema(description = "指标编码；不传时自动生成 M{候选ID}")
    private String code;

    @Schema(description = "指标名称；不传时使用候选名")
    private String name;

    @Schema(description = "单位；不传时使用后缀猜测值")
    private String unit;

    @Schema(description = "口径描述；不传时使用证据片段")
    private String definition;

    @Schema(description = "计算方式：remote（缺省）/ local / metric_service")
    private String calcMode;

    @Schema(description = "粒度：day / month / year")
    private String granularity;

    @Schema(description = "维度")
    private List<String> dimensions;
}
