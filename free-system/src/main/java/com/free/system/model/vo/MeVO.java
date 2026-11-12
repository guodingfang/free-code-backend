package com.free.system.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Data;

import java.util.List;

@Schema(description = "当前用户信息响应")
@Data
@Builder
public class MeVO {

    @Schema(description = "用户信息")
    private UserInfo user;

    @Schema(description = "权限码列表，* 表示全量权限")
    private List<String> permissions;

    @Schema(description = "按钮权限码列表（sys_menu.type=button），* 表示全量权限")
    private List<String> actionPermissions;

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
