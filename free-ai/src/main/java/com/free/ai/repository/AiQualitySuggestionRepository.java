package com.free.ai.repository;

import com.free.ai.model.document.AiQualitySuggestion;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface AiQualitySuggestionRepository extends MongoRepository<AiQualitySuggestion, String> {

    Optional<AiQualitySuggestion> findByDedupKey(String dedupKey);

    List<AiQualitySuggestion> findByStatusOrderByCreatedAtDesc(String status);

    List<AiQualitySuggestion> findTop50ByOrderByCreatedAtDesc();

    List<AiQualitySuggestion> findByStatusAndEffectDueAtBefore(String status, LocalDateTime time);

    long countByStatus(String status);
}
