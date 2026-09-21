package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
@Schema(description = "更新字典参数")
public class DictUpdateDTO extends DictCreateDTO {

    @NotNull(message = "ID不能为空")
    @Schema(description = "字典ID")
    private Long id;
}
