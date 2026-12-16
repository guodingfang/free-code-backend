package com.free.page.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
@Schema(description = "物料标签及数量")
public class MaterialTagVO {

    private String tag;

    @Schema(description = "该标签下的有效物料数量")
    private long count;
}
