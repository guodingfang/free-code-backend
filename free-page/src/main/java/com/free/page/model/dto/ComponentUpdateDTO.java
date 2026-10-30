package com.free.page.model.dto;

import com.free.common.validation.UpdateGroup;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Schema(description = "更新组件请求")
@Data
@EqualsAndHashCode(callSuper = true)
public class ComponentUpdateDTO extends ComponentCreateDTO {

    @Schema(description = "组件ID", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "id 不能为空", groups = UpdateGroup.class)
    private Long id;
}
