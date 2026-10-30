package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.List;
import java.util.Map;

@Data
@Schema(description = "创建字典参数")
public class DictCreateDTO {

    @NotBlank(message = "字典类型不能为空")
    @Schema(description = "字典类型编码", example = "gender")
    private String dictType;

    @NotBlank(message = "字典类型名称不能为空")
    @Schema(description = "字典类型名称", example = "性别")
    private String dictTypeName;

    @Schema(description = "所属模块ID列表（可空；空=不归属任何模块）")
    private List<Long> moduleIds;

    @Schema(description = "字典项列表")
    private List<Map<String, String>> items;

    @Schema(description = "备注")
    private String remark;
}
