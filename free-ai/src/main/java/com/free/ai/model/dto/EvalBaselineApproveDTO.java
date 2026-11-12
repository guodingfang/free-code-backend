package com.free.ai.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
@Schema(description = "确认某个 live run 为正式基线")
public class EvalBaselineApproveDTO {

    @NotBlank(message = "runId 不能为空")
    @Schema(description = "live 基线目录名", example = "2026-11-11-run3")
    private String runId;

    @Size(max = 500, message = "reason 最长 500 字")
    @Schema(description = "审批原因")
    private String reason;
}
