package com.free.ai.repository;

import com.free.ai.model.document.AiMessageDoc;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;

public interface AiMessageRepository extends MongoRepository<AiMessageDoc, String> {

    List<AiMessageDoc> findByConversationIdAndUserIdOrderByCreatedAtAsc(String conversationId, String userId);

    /**
     * 按会话取全部消息（正序）。
     * <p>
     * 采集要从中找「紧邻助手消息之前的那条 user 消息」作为需求原文，
     * 所以必须正序且不按 userId 过滤 —— 采集拿不到当前登录人。
     */
    List<AiMessageDoc> findByConversationIdOrderByCreatedAtAsc(String conversationId);
}
