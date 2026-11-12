package com.free.ai.service;

import com.free.ai.model.dto.ChatStreamDTO;
import com.free.ai.model.vo.AiConfigVO;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * AI 对话 / 生成入口。
 */
public interface AiChatService {

    AiConfigVO config();

    SseEmitter stream(ChatStreamDTO dto, Long userId);
}
