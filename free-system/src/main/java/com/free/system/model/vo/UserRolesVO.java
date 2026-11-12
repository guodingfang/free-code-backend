package com.free.system.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
@Schema(description = "用户角色")
public class UserRolesVO {

    private Long userId;
    private List<Long> roleIds;
    private List<String> roleCodes;
}
