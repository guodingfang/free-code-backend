package com.free.ai.model.dto;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 确认 Plan：保存用户编辑后的版本。
 */
@Data
@Schema(description = "确认页面规划")
public class PagePlanConfirmDTO {

    @NotBlank(message = "planId 不能为空")
    private String planId;

    @NotNull(message = "plan 不能为空")
    @Schema(description = "用户编辑后的完整 Plan JSON")
    private JsonNode plan;
}
