package com.free.ai.service;

import com.free.ai.model.document.AiConversationDoc;
import com.free.ai.model.document.AiMessageDoc;
import com.free.ai.model.dto.ConversationListDTO;
import com.free.ai.model.vo.ConversationDetailVO;
import com.free.ai.model.vo.ConversationVO;
import com.free.common.core.PageResult;

import java.util.List;

/**
 * AI 会话与消息。
 */
public interface ConversationService {

    AiConversationDoc create(Long userId, String scene, String pageId, String firstMessage);

    AiConversationDoc getOwned(String id, Long userId);

    PageResult<ConversationVO> list(Long userId, ConversationListDTO dto);

    ConversationDetailVO detail(String id, Long userId);

    List<AiMessageDoc> recentMessages(String conversationId, Long userId, int limit);

    void rename(String id, Long userId, String title);

    void delete(String id, Long userId);

    void updatePageId(String id, Long userId, String pageId);

    void saveMessage(AiMessageDoc message);
}
