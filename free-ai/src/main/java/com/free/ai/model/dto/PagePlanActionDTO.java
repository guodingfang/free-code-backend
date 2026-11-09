package com.free.ai.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 驳回 Plan。
 */
@Data
@Schema(description = "驳回页面规划")
public class PagePlanActionDTO {

    @NotBlank(message = "planId 不能为空")
    private String planId;
}
