package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
@Schema(description = "物料列表查询参数")
public class MaterialListDTO extends GenericListDTO {

    /** 物料类型筛选：image / icon / json / file；不传返回全部 */
    @Schema(description = "物料类型筛选", example = "image")
    private String type;
}
