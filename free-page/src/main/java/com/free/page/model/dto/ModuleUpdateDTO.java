package com.free.page.model.dto;

import com.free.common.validation.UpdateGroup;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
@Schema(description = "更新模块请求")
public class ModuleUpdateDTO extends ModuleCreateDTO {

    @Schema(description = "模块ID", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "id 不能为空", groups = UpdateGroup.class)
    private Long id;
}
