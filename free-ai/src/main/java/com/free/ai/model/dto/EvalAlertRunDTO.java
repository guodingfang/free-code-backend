package com.free.ai.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "触发一次评测告警")
public class EvalAlertRunDTO {

    @Schema(description = "live runId；不传则使用最新 run", example = "2026-11-11-run3")
    private String runId;
}
