package com.free.ai.repository;

import com.free.ai.model.document.AiQualityCandidate;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;
import java.util.Optional;

public interface AiQualityCandidateRepository extends MongoRepository<AiQualityCandidate, String> {

    Optional<AiQualityCandidate> findByPromptHash(String promptHash);

    List<AiQualityCandidate> findByStatusOrderByMagnitudeDesc(String status);

    List<AiQualityCandidate> findAllByOrderByCreatedAtDesc();

    List<AiQualityCandidate> findBySampleId(String sampleId);

    long countByStatus(String status);
}
