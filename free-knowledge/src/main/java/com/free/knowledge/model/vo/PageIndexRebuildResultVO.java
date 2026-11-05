package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Schema(description = "页面索引重建结果")
public class PageIndexRebuildResultVO {

    private Long pageId;

    private Integer version;

    private String schemaHash;

    private Integer componentCount;

    private String summary;

    /** schemaHash 与上次相同且未 force 时为 false */
    private Boolean changed;

    private LocalDateTime indexedAt;
}
