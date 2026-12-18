package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.List;

@Data
@EqualsAndHashCode(callSuper = true)
@Schema(description = "物料列表查询参数")
public class MaterialListDTO extends GenericListDTO {

    /** 物料类型筛选：image / icon / json / file；不传返回全部 */
    @Schema(description = "物料类型筛选", example = "image")
    private String type;

    /** 空间筛选；不传返回全部空间 */
    @Schema(description = "空间 ID 筛选；不传返回全部空间")
    private Long spaceId;

    /** 模块筛选：只取该模块关联的空间；不传返回全部空间 */
    @Schema(description = "模块 ID 筛选；传入时只返回关联到该模块的空间里的物料（不含默认空间）")
    private Long moduleId;

    /** 标签筛选（多标签 AND：物料必须同时包含这些标签） */
    @Schema(description = "标签筛选（AND 语义）", example = "[\"新能源\",\"深色\"]")
    private List<String> tags;
}
