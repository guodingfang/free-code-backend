package com.free.knowledge.model.vo;

import com.free.knowledge.model.dto.FieldMappingDTO;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 统一关联视图。source/target 按请求方向返回（sourceType 决定谁在左侧），
 * stale=true 表示目标已删除或无法解析（例如 free-page 中页面 / 数据源不存在）。
 */
@Data
@Schema(description = "统一关联项")
public class LinkItemVO {

    private Long id;

    /** document / page / metric / dataSource */
    private String sourceType;

    private Long sourceId;

    private String sourceName;

    /** document / page / metric / dataSource */
    private String targetType;

    private Long targetId;

    private String targetName;

    private String linkType;

    private Long evidenceChunkId;

    /** 指标关联：自动匹配置信度；人工关联为空 */
    private java.math.BigDecimal confidence;

    /** 指标关联：manual / auto */
    private String source;

    /** 指标关联：suggested / confirmed / rejected */
    private String status;

    private String env;

    private Integer priority;

    /** 指标 ↔ 数据源字段映射（数组契约） */
    private List<FieldMappingDTO> fieldMappings;

    /** 目标已删除 / 无法解析 */
    private Boolean stale;

    /**
     * stale 的原因：{@code missing} 表示目标确认不存在（可放心解除），
     * {@code unreachable} 表示 free-page 暂时不可达（可能只是抖动）。
     * stale=false 时为 null。
     */
    private String staleReason;

    private LocalDateTime createdAt;
}
