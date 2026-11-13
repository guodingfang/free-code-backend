package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
@Schema(description = "指标值")
public class MetricValueVO {

    private String code;
    private String name;
    private String value;
    private String unit;
    private String change;
    private String source;
    private Boolean stale;
    private LocalDateTime asOf;
}
