package com.free.system.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
@Schema(description = "签发票据响应")
public class TicketVO {

    @Schema(description = "一次性票据")
    private String ticket;

    @Schema(description = "有效期（秒）", example = "60")
    private Integer expiresIn;
}
