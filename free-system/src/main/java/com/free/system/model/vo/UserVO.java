package com.free.system.model.vo;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 用户视图对象（无 password）
 */
@Data
@Builder
public class UserVO {

    private String id;
    private String username;
    private String nickname;
    private Integer status;
    private List<String> roleIds;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
