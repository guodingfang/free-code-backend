package com.free.system.model.vo;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 角色视图对象
 */
@Data
@Builder
public class RoleVO {

    private String id;
    private String code;
    private String name;
    private String description;
    private Integer isBuiltin;
    private List<String> menuCodes;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
