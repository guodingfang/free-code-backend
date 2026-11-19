package com.free.ai.model.dto;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * Plan 请求：同步返回结构化规划，不落 SSE。
 * <p>
 * 首次规划传 {@code message}；补充信息后重新规划传 {@code planId}（加可选 {@code basePlan/answers/feedback}）。
 */
@Data
@Schema(description = "页面规划请求")
public class PagePlanDTO {

    @Size(max = 60000, message = "message 不能超过 60000 字符")
    @Schema(description = "首次规划的需求原文；再规划时可选，作为额外指令")
    private String message;

    @Schema(description = "上一版规划草稿 ID；再规划时必填")
    private String planId;

    @Schema(description = "用户在卡片上编辑后的 Plan；不传则使用草稿中的 planJson")
    private JsonNode basePlan;

    @Size(max = 20, message = "answers 最多 20 项")
    @Schema(description = "与上一版 openQuestions 同序的补充回答，空串表示未回答")
    private List<@Size(max = 2000, message = "单条补充不能超过 2000 字符") String> answers;

    @Size(max = 4000, message = "feedback 不能超过 4000 字符")
    @Schema(description = "其他补充要求")
    private String feedback;

    @Schema(description = "可选会话 ID；只用于取历史，不新建会话")
    private String conversationId;

    @Size(max = 4, message = "最多 4 张参考图")
    @Schema(description = "参考图 id 列表：先调 /api/ai/images/upload 获取。"
            + "图片只用于理解需求，不会写进生成的 PageSchema")
    private List<String> imageIds;

    @Valid
    @Schema(description = "规划上下文")
    private PagePlanContextDTO context = new PagePlanContextDTO();
}
