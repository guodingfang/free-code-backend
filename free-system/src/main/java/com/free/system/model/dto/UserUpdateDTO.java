package com.free.system.model.dto;

import com.free.common.validation.UpdateGroup;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Schema(description = "更新用户请求")
@Data
@EqualsAndHashCode(callSuper = true)
public class UserUpdateDTO extends UserCreateDTO {

    @Schema(description = "用户ID", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "id 不能为空", groups = UpdateGroup.class)
    private Long id;
}
