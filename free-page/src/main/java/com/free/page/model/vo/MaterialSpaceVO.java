package com.free.page.model.vo;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
@Schema(description = "物料空间视图对象")
public class MaterialSpaceVO {

    private String id;

    private String code;

    private String name;

    private String description;

    private String ownerId;

    private String ownerName;

    @Schema(description = "是否默认空间（不可删除）")
    @JsonProperty("isDefault")
    private boolean defaultSpace;

    private Integer sort;

    @Schema(description = "绑定的模块 ID；NULL=共享（默认空间恒为空）")
    private Long moduleId;

    @Schema(description = "空间下有效物料数量")
    private long materialCount;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
