package com.free.ai.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.model.document.AiPageDraftDoc;
import com.free.ai.model.dto.ChatStreamDTO;
import com.free.ai.model.dto.PageGenerateDTO;
import com.free.ai.model.dto.PagePlanActionDTO;
import com.free.ai.model.dto.PagePlanConfirmDTO;
import com.free.ai.model.dto.PagePlanDTO;
import com.free.ai.model.vo.PagePlanActionVO;
import com.free.ai.model.vo.PagePlanVO;
import com.free.ai.service.AiChatService;
import com.free.ai.service.PagePlanService;
import com.free.ai.support.AiJson;
import com.free.common.constant.ResultCode;
import com.free.common.core.R;
import com.free.common.exception.BusinessException;
import com.free.common.security.UserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 先规划后生成：Plan 同步接口 + 按 Plan 生成的 SSE 接口。
 */
@Tag(name = "AI 页面规划", description = "先规划后生成：Plan 评审/确认，再按 Plan 生成 PageSchema（SSE）")
@RestController
@RequestMapping("/api/ai/page")
@RequiredArgsConstructor
public class AiPageController {

    private final PagePlanService pagePlanService;
    private final AiChatService aiChatService;
    private final AiJson aiJson;

    @Operation(summary = "生成页面规划（同步）",
            description = "检索知识引用 + 组件目录后同步调用模型，返回结构化 Plan 并落 ai_page_drafts；"
                    + "知识不可用时降级为无引用，不阻塞规划")
    @PostMapping("/plan")
    public R<PagePlanVO> plan(@Valid @RequestBody PagePlanDTO dto) {
        return R.ok(pagePlanService.plan(dto, currentUserId()));
    }

    @Operation(summary = "确认页面规划", description = "保存用户编辑后的 Plan，status=confirmed")
    @PostMapping("/plan/confirm")
    public R<PagePlanActionVO> confirm(@Valid @RequestBody PagePlanConfirmDTO dto) {
        return R.ok(pagePlanService.confirm(dto, currentUserId()));
    }

    @Operation(summary = "驳回页面规划", description = "status=rejected")
    @PostMapping("/plan/reject")
    public R<PagePlanActionVO> reject(@Valid @RequestBody PagePlanActionDTO dto) {
        return R.ok(pagePlanService.reject(dto.getPlanId(), currentUserId()));
    }

    @Operation(summary = "按规划生成页面（SSE）",
            description = "场景 page_generate_from_plan；事件沿用 meta/reasoning/delta/ping/done/error。"
                    + "done.result 增加 validation，errors 非空时最多自动修复 1 轮")
    @ApiResponse(responseCode = "200", description = "SSE 事件流",
            content = @Content(mediaType = "text/event-stream", schema = @Schema(type = "string")))
    @PostMapping("/generate")
    public SseEmitter generate(@Valid @RequestBody PageGenerateDTO dto,
                               HttpServletResponse response) {
        Long userId = currentUserId();
        String planId = dto.getPlanId();
        AiPageDraftDoc draft = null;
        if (planId != null && !planId.isBlank()) {
            draft = pagePlanService.getOwned(planId, userId);
            if (!"confirmed".equals(draft.getStatus())) {
                throw new BusinessException(ResultCode.BUSINESS_ERROR, "该规划尚未确认，不能生成页面");
            }
        }
        JsonNode plan = dto.getPlan();
        if (plan == null || plan.isNull()) {
            plan = draft == null ? null : aiJson.tryRead(draft.getPlanJson());
        }
        if (plan == null || !plan.isObject()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "planId 或 plan 至少提供一个");
        }
        String pageId = dto.getPageId();
        if ((pageId == null || pageId.isBlank()) && draft != null) {
            pageId = draft.getPageId();
        }

        ChatStreamDTO stream = new ChatStreamDTO();
        stream.setScene("page_generate_from_plan");
        stream.setConversationId(dto.getConversationId());
        stream.setPageId(pageId);
        stream.setMessage(dto.getMessage() != null && !dto.getMessage().isBlank()
                ? dto.getMessage() : "请按已确认的规划生成完整 PageSchema");
        // 参考图透传：真正取图与拼接发生在 buildMessages 之后（见 AiImageService.decorate）
        stream.setImageIds(dto.getImageIds());

        com.free.ai.model.dto.ChatContextDTO context = new com.free.ai.model.dto.ChatContextDTO();
        context.setPageSchema(dto.getPageSchema() != null && dto.getPageSchema().isObject()
                ? dto.getPageSchema() : emptySchema(pageId));
        context.setComponentCatalog(dto.getComponentCatalog());
        context.setLocale(dto.getLocale());
        // 模块是参考页/物料/指标按模块过滤的依据。page/generate 的请求体可能不带 moduleId
        // （前端只传 planId），这里按「请求 moduleId → 规划草稿的 moduleId」补齐；
        // 都没有就留空，由 ChatContextPreparer 再回退 pageSchema.moduleId。
        String moduleId = dto.getModuleId();
        if ((moduleId == null || moduleId.isBlank()) && draft != null) {
            moduleId = draft.getModuleId();
        }
        if (moduleId != null && !moduleId.isBlank()) {
            context.putExtra("moduleId", aiJson.mapper().getNodeFactory().textNode(moduleId));
        }
        if (planId != null && !planId.isBlank()) {
            context.putExtra("planId", aiJson.mapper().getNodeFactory().textNode(planId));
        }
        context.putExtra("plan", plan);
        JsonNode citations = plan.get("citations");
        if (citations != null && citations.isArray()) {
            context.putExtra("citations", citations);
        }
        stream.setContext(context);

        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache, no-transform");
        response.setHeader("X-Accel-Buffering", "no");
        response.setHeader(HttpHeaders.CONNECTION, "keep-alive");
        return aiChatService.stream(stream, userId);
    }

    private ObjectNode emptySchema(String pageId) {
        ObjectNode schema = aiJson.mapper().createObjectNode();
        if (pageId != null && !pageId.isBlank()) {
            schema.put("pageId", pageId);
        }
        schema.putArray("elements");
        schema.putObject("elementsMap");
        schema.putObject("apis");
        schema.putObject("dicts");
        schema.putArray("variables");
        schema.putObject("config");
        return schema;
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(ResultCode.UNAUTHORIZED, "未认证");
        }
        return userId;
    }
}
