package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * 组件批量导入（前端组件注册表导出 → 一次性 upsert）。
 * <p>
 * 按 {@code code} 匹配已有组件：存在则更新元数据与描述符，不存在则新建。
 * 单次导入在一个事务内完成，任一项校验失败整批回滚。
 */
@Data
@Schema(description = "组件批量导入请求")
public class ComponentImportDTO {

    @Schema(description = "组件列表，最多 1000 项", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotEmpty(message = "导入列表不能为空")
    @Size(max = 1000, message = "单次最多导入 1000 个组件")
    @Valid
    private List<ComponentImportItemDTO> items;
}
