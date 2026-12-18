package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
@Schema(description = "设置页面访问路径请求")
public class PagePathDTO {

    @Schema(description = "页面ID", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "id 不能为空")
    private Long id;

    /**
     * 访问路径原文，如 {@code private-data-management/unit-electricity}。
     * 传空串或 null 表示清空路径（页面只能用 /&lt;pageId&gt; 访问）。
     */
    @Schema(description = "访问路径原文（大小写不敏感，后端存原文 + 规范化值）；传空表示清空",
            example = "private-data-management/unit-electricity")
    private String path;
}
