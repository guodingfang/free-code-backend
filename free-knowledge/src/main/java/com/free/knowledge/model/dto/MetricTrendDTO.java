package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "指标趋势查询")
public class MetricTrendDTO {

    @Schema(description = "趋势 code，当前支持 NE_REVENUE_TREND")
    private String code;

    @Schema(description = "取数基准日 yyyy-MM-dd；缺省为昨天")
    private String nowSubDate;
}
