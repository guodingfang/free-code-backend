package com.free.page.model.dto;

import com.free.common.validation.UpdateGroup;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
@Schema(description = "更新样式集参数")
public class StyleSetUpdateDTO extends StyleSetCreateDTO {

    @NotNull(message = "ID不能为空", groups = UpdateGroup.class)
    @Schema(description = "样式集ID")
    private Long id;
}
