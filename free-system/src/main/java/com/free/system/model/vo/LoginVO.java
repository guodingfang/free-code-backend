package com.free.system.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Data;

import java.util.List;

@Schema(description = "登录响应")
@Data
@Builder
public class LoginVO {

    @Schema(description = "JWT access token")
    private String token;

    @Schema(description = "access token 有效期（秒）")
    private Long expiresIn;

    @Schema(description = "刷新令牌")
    private String refreshToken;

    @Schema(description = "用户信息")
    private UserInfo user;

    @Data
    @Builder
    public static class UserInfo {
        @Schema(description = "用户ID")
        private Long id;
        @Schema(description = "用户名")
        private String username;
        @Schema(description = "昵称")
        private String nickname;
        @Schema(description = "角色ID列表")
        private List<Long> roleIds;
    }
}
