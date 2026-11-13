package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
@Schema(description = "指标源健康状态")
public class MetricValueHealthVO {

    private Boolean configured;
    private Boolean tokenExpired;
    private LocalDateTime tokenExpiresAt;
    private Boolean upstreamOk;
    private String message;
    private LocalDateTime checkedAt;
}
