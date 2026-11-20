package com.free.ai.repository;

import com.free.ai.model.document.AiGenMetric;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.time.LocalDateTime;
import java.util.List;

public interface AiGenMetricRepository extends MongoRepository<AiGenMetric, String> {

    List<AiGenMetric> findByCreatedAtAfter(LocalDateTime after);

    List<AiGenMetric> findTop2000ByCreatedAtAfterOrderByCreatedAtAsc(LocalDateTime after);

    long countByCreatedAtAfter(LocalDateTime after);
}
