package com.free.ai.repository;

import com.free.ai.model.document.AiConversationDoc;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.Optional;

public interface AiConversationRepository extends MongoRepository<AiConversationDoc, String> {

    Optional<AiConversationDoc> findByIdAndUserIdAndDeleted(String id, String userId, Integer deleted);
}
