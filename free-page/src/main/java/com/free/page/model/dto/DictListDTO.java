package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
@Schema(description = "字典列表查询参数")
public class DictListDTO extends GenericListDTO {

    @Schema(description = "字典类型精确筛选", example = "device_status")
    private String dictType;

    /** 兼容前端使用 code 传字典类型 */
    @Schema(description = "字典类型精确筛选（dictType 的别名）", example = "device_status")
    private String code;
}
