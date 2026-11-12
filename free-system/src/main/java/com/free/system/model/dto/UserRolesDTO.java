package com.free.system.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
@Schema(description = "内部查询用户角色")
public class UserRolesDTO {

    @NotNull(message = "userId 不能为空")
    private Long userId;
}
