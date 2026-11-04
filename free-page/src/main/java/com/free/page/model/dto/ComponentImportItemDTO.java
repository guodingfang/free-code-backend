package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * 批量导入的单个组件项。
 * <p>
 * system / business 必须带 {@code schema}；composite 可带 {@code content}。
 * 更新已有组件时，{@code schema}/{@code content} 缺省表示保留原描述符。
 */
@Data
@Schema(description = "批量导入的单个组件")
public class ComponentImportItemDTO {

    @Schema(description = "组件编码（PageSchema element.type），导入时作为 upsert 键", example = "line-chart")
    @NotBlank(message = "组件编码不能为空")
    private String code;

    @Schema(description = "组件名称", example = "折线图")
    @NotBlank(message = "组件名称不能为空")
    private String name;

    @Schema(description = "组件类别：system/composite/business，缺省 composite", example = "system")
    private String type;

    @Schema(description = "编辑器组件面板分组", example = "Charts")
    private String groupName;

    @Schema(description = "组件图标：图标名或 URL", example = "icon-line-chart")
    private String icon;

    @Schema(description = "组件描述")
    private String description;

    @Schema(description = "状态：1启用 0停用 2下线 3废弃；缺省 1")
    private Integer status;

    @Schema(description = "是否禁用（兼容旧注册表导出）：0 可用 / 1 禁用；status 优先")
    private Integer disabled;

    @Schema(description = "面板排序", example = "10")
    private Integer sort;

    @Schema(description = "版本号", example = "1.0.0")
    private String version;

    @Schema(description = "允许包含的子组件类型")
    private List<String> childTypes;

    @Schema(description = "system/business 描述符（整份前端 *Schema.ts：attrs/config/events/slots），存 MongoDB")
    private Map<String, Object> schema;

    @Schema(description = "composite 的组合结构（由基础组件搭出的样式/结构），存 MongoDB")
    private Map<String, Object> content;
}
