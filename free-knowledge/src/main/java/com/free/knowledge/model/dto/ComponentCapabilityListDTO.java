package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "组件能力列表查询")
public class ComponentCapabilityListDTO {

    @Schema(description = "组件 code / 名称 / 描述关键词")
    private String keyword;

    @Schema(description = "面板分组")
    private String groupName;

    @Schema(description = "类别：system / composite / business")
    private String source;

    private Integer page;

    private Integer pageSize;
}
