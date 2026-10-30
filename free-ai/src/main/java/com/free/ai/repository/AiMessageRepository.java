package com.free.ai.repository;

import com.free.ai.model.document.AiMessageDoc;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;

public interface AiMessageRepository extends MongoRepository<AiMessageDoc, String> {

    List<AiMessageDoc> findByConversationIdAndUserIdOrderByCreatedAtAsc(String conversationId, String userId);
}
