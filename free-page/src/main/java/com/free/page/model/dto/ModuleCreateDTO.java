package com.free.page.model.dto;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.free.page.util.StrictStringListDeserializer;
import com.free.page.util.StrictObjectDeserializer;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.List;
import java.util.Map;

@Data
@Schema(description = "创建模块请求")
public class ModuleCreateDTO {

    @Schema(description = "模块编码", requiredMode = Schema.RequiredMode.REQUIRED, example = "user-center")
    @NotBlank(message = "模块编码不能为空")
    private String code;

    @Schema(description = "URL 段（kebab）。不传则按 code 自动生成，如 newEnergyShaanxi → new-energy-shaanxi",
            example = "new-energy-shaanxi")
    private String slug;

    @Schema(description = "模块名称", requiredMode = Schema.RequiredMode.REQUIRED, example = "用户中心")
    @NotBlank(message = "模块名不能为空")
    private String name;

    @Schema(description = "模块描述")
    private String description;

    @Schema(description = "状态：1启用 0停用", example = "1")
    private Integer status;

    @Schema(description = "负责人")
    private String leader;

    @Schema(description = "图标")
    private String icon;

    @Schema(description = "环境配置")
    private Map<String, Object> envs;

    @Schema(description = "关联样式集ID列表")
    private List<Long> styleSetIds;

    @Schema(description = "默认字典作用域")
    private Map<String, Object> defaultDictScopes;

    @Schema(description = "拦截器配置")
    private Object interceptors;

    @Schema(description = "关联的物料空间 ID 列表（全量替换；不传则不修改；传空数组表示解除全部关联）")
    private List<String> materialSpaceIds;

    @Schema(description = "已启用的扩展能力 id 列表（字符串数组；去重、忽略空值；不校验能力是否已安装；update 不传=不修改）",
            example = "[\"date-switch\"]")
    @JsonDeserialize(using = StrictStringListDeserializer.class)
    private List<String> extensions;

    @Schema(description = "模块级扩展能力默认配置（按能力 id 索引的 JSON 对象，原样存取；update 不传=不修改；传 {} = 清空）",
            example = "{\"date-switch\":{\"segments\":[{\"id\":\"seg_2026\",\"label\":\"2026 年\",\"start\":\"2026-01-01\",\"end\":\"2026-12-31\"}]}}")
    @JsonDeserialize(using = StrictObjectDeserializer.class)
    private Map<String, Object> extensionConfigs;
}
