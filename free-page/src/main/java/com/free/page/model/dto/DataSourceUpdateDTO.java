package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
@Schema(description = "更新数据源参数")
public class DataSourceUpdateDTO extends DataSourceCreateDTO {

    @NotNull(message = "ID不能为空")
    @Schema(description = "数据源ID")
    private Long id;
}
