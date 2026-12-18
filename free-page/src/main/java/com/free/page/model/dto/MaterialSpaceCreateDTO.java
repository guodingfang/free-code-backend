package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
@Schema(description = "创建物料空间参数")
public class MaterialSpaceCreateDTO {

    @NotBlank(message = "空间名称不能为空")
    @Size(max = 100, message = "空间名称不能超过 100 个字符")
    @Schema(description = "空间名称", example = "新能源项目")
    private String name;

    @Size(max = 50, message = "空间编码不能超过 50 个字符")
    @Schema(description = "空间编码（可空；空则自动生成）", example = "new-energy")
    private String code;

    @Size(max = 255, message = "空间说明不能超过 255 个字符")
    @Schema(description = "空间说明")
    private String description;

    @Schema(description = "排序（升序，越小越靠前）", example = "0")
    private Integer sort;

    @Schema(description = "绑定的模块 ID；不传/0 = 共享", example = "2112373170365976578")
    private Long moduleId;
}
