package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Schema(description = "组件能力同步结果")
public class ComponentSyncResultVO {

    private Integer fetched;

    private Integer created;

    private Integer updated;

    private Integer skipped;

    @Schema(description = "同步后带 machine-readable 契约的组件数（含 registry/manual 维护的）")
    private Integer withContract;

    private LocalDateTime syncedAt;
}
