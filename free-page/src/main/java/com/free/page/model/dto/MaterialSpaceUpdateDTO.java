package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
@Schema(description = "更新物料空间参数")
public class MaterialSpaceUpdateDTO {

    @NotNull(message = "id 不能为空")
    @Schema(description = "空间 ID", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long id;

    @Size(max = 100, message = "空间名称不能超过 100 个字符")
    @Schema(description = "空间名称（不传则不修改）")
    private String name;

    @Size(max = 50, message = "空间编码不能超过 50 个字符")
    @Schema(description = "空间编码（不传则不修改）")
    private String code;

    @Size(max = 255, message = "空间说明不能超过 255 个字符")
    @Schema(description = "空间说明（不传则不修改；传空串清空）")
    private String description;

    @Schema(description = "排序（不传则不修改）")
    private Integer sort;

    @Schema(description = "绑定的模块 ID（不传则不修改；0 = 解除绑定/共享）")
    private Long moduleId;
}
