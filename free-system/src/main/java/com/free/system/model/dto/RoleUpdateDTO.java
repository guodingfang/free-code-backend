package com.free.system.model.dto;

import com.free.common.validation.UpdateGroup;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Schema(description = "更新角色请求")
@Data
@EqualsAndHashCode(callSuper = true)
public class RoleUpdateDTO extends RoleCreateDTO {

    @Schema(description = "角色ID", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "id 不能为空", groups = UpdateGroup.class)
    private Long id;
}
