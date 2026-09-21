package com.free.system.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
@Schema(description = "刷新令牌响应")
public class RefreshVO {

    @Schema(description = "新的 JWT access token")
    private String token;

    @Schema(description = "access token 有效期（秒）")
    private Long expiresIn;

    @Schema(description = "新的刷新令牌（旋转后）")
    private String refreshToken;
}
