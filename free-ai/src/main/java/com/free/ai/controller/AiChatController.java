package com.free.ai.controller;

import com.free.ai.model.dto.ChatStreamDTO;
import com.free.ai.model.vo.AiConfigVO;
import com.free.ai.service.AiChatService;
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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Tag(name = "AI 助手", description = "页面生成/修改与接口、结构、Mock、契约、文案、动作、变量、字典、诊断、样式集场景，SSE 流式返回")
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
public class AiChatController {

    private final AiChatService aiChatService;

    @Operation(summary = "AI 能力探测", description = "返回是否启用、可用模型、已注册场景、流参数与限额；不返回密钥")
    @GetMapping("/config")
    public R<AiConfigVO> config() {
        return R.ok(aiChatService.config());
    }

    @Operation(summary = "AI 场景对话（SSE）",
            description = "POST 后以 text/event-stream 返回 meta/reasoning/delta/ping/done/error 事件；"
                    + "流开始前的错误仍是普通 JSON R。场景由请求 body 的 scene 决定")
    @ApiResponse(responseCode = "200", description = "SSE 事件流",
            content = @Content(mediaType = "text/event-stream", schema = @Schema(type = "string")))
    @PostMapping("/chat/stream")
    public SseEmitter chatStream(@Valid @RequestBody ChatStreamDTO dto, HttpServletResponse response) {
        Long userId = currentUserId();
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache, no-transform");
        response.setHeader("X-Accel-Buffering", "no");
        response.setHeader(HttpHeaders.CONNECTION, "keep-alive");
        return aiChatService.stream(dto, userId);
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(ResultCode.UNAUTHORIZED, "未认证");
        }
        return userId;
    }
}
