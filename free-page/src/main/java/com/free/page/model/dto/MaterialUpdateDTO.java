package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

@Data
@Schema(description = "更新物料元数据参数")
public class MaterialUpdateDTO {

    @NotNull(message = "id 不能为空")
    @Schema(description = "物料 ID", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long id;

    @Size(max = 100, message = "物料名称不能超过 100 个字符")
    @Schema(description = "物料展示名称（不传则不修改）")
    private String name;

    @Schema(description = "物料类型：image / icon / json / file（不传则不修改；必须与文件内容兼容）")
    private String type;

    @Schema(description = "迁移到的目标空间 ID（不传则不修改）")
    private Long spaceId;

    @Schema(description = "标签列表（不传则不修改；传空数组清空标签；最多 10 个，单个 ≤20 字符）")
    private List<String> tags;
}
