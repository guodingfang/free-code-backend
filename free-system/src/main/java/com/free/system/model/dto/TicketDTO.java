package com.free.system.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
@Schema(description = "签发一次性票据请求")
public class TicketDTO {

    @NotBlank(message = "target 不能为空")
    @Schema(description = "目标应用", allowableValues = {"editor", "renderer"}, requiredMode = Schema.RequiredMode.REQUIRED)
    private String target;
}
