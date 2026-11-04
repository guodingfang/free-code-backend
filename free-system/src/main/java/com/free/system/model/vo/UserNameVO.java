package com.free.system.model.vo;

import lombok.Builder;
import lombok.Data;

/**
 * 内部接口：用户名称视图。
 * <p>
 * 只返回展示所需的最小字段，不包含密码、角色等敏感信息。
 */
@Data
@Builder
public class UserNameVO {

    private String id;
    private String username;
    private String nickname;
}
