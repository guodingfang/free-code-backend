package com.free.page.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
@Schema(description = "物料视图对象")
public class MaterialVO {

    private String id;

    @Schema(description = "展示名称")
    private String name;

    @Schema(description = "类型：image / icon / json / file")
    private String type;

    @Schema(description = "原始文件名")
    private String filename;

    @Schema(description = "MIME 类型")
    private String contentType;

    @Schema(description = "可直接用于组件 src/icon 等属性的 URL，例如 /api/materials/asset?key=...")
    private String url;

    @Schema(description = "字节数")
    private long size;

    @Schema(description = "位图宽（非位图为 null）")
    private Integer width;

    @Schema(description = "位图高（非位图为 null）")
    private Integer height;

    private String sha256;

    private String uploaderId;

    private String uploaderName;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
