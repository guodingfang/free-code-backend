package com.free.ai.model.vo;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * Plan 结果。顶层便利字段与 {@code plan} 内容一致，前端可直接渲染或整体编辑后再确认。
 */
@Data
@Builder
@Schema(description = "页面规划结果")
public class PagePlanVO {

    private String planId;
    @Schema(description = "上一版草稿 ID；首次规划为 null")
    private String parentPlanId;
    @Schema(description = "规划轮次，首次为 1")
    private Integer round;
    private String conversationId;
    private String summary;
    private JsonNode sections;
    @Schema(description = "已校正的引用列表：只保留检索结果中真实存在的 chunkId")
    private JsonNode citations;
    private JsonNode risks;
    private JsonNode openQuestions;
    @Schema(description = "high / medium / low")
    private String confidence;

    @Schema(description = "完整 Plan JSON，确认时可原样回传")
    private JsonNode plan;

    @Schema(description = "降级/校正提示，例如知识检索不可用、丢弃了未知引用")
    private List<String> warnings;

    @Schema(description = "实际使用的检索模式")
    private String mode;
    private Boolean vectorUsed;
    private Boolean fallback;
    /** 本次规划注入的规则 id；排查"为什么这一版规划突然变了"时看它 */
    private List<String> lessonIds;
    /** 本次规划注入的变体 id；与规则分开记，两类证据强度不同 */
    private List<String> variantIds;
}
