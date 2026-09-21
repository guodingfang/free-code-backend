package com.free.system.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
@Schema(description = "票据兑换 token 请求")
public class ExchangeDTO {

    @NotBlank(message = "ticket 不能为空")
    @Schema(description = "一次性票据", requiredMode = Schema.RequiredMode.REQUIRED)
    private String ticket;
}
