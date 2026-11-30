package com.free.ai.repository;

import com.free.ai.model.document.AiGenLesson;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;
import java.util.Optional;

public interface AiGenLessonRepository extends MongoRepository<AiGenLesson, String> {

    Optional<AiGenLesson> findByDedupKey(String dedupKey);

    List<AiGenLesson> findByStatusOrderByCreatedAtDesc(String status);

    List<AiGenLesson> findByStatusInOrderByCreatedAtDesc(List<String> statuses);

    List<AiGenLesson> findByStatusOrderByInjectionCountAsc(String status);

    List<AiGenLesson> findByStatusAndKindOrderByCreatedAtDesc(String status, String kind);

    List<AiGenLesson> findAllByOrderByCreatedAtDesc();

    long countByStatus(String status);
}
