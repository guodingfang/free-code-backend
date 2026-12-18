package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

/**
 * 设置模块关联的物料空间（全量替换）。
 */
@Data
@Schema(description = "设置模块关联的物料空间")
public class ModuleMaterialSpacesDTO {

    @Schema(description = "模块 ID", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "moduleId 不能为空")
    private Long moduleId;

    /**
     * 目标空间 ID 列表；空数组表示解除该模块的全部关联。
     * <p>
     * 用字符串（雪花 ID 在 JSON 里按字符串传，避免 JS 精度丢失），服务端再转成 Long。
     */
    @Schema(description = "空间 ID 列表（字符串；全量替换；空数组=解除全部关联）",
            example = "[\"2133365748259270658\"]")
    @NotNull(message = "spaceIds 不能为空（解除全部请传空数组）")
    private List<String> spaceIds;
}
