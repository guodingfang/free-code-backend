package com.free.ai.repository;

import com.free.ai.model.document.AiEvalBaseline;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;
import java.util.Optional;

public interface AiEvalBaselineRepository extends MongoRepository<AiEvalBaseline, String> {

    Optional<AiEvalBaseline> findByRunId(String runId);

    List<AiEvalBaseline> findAllByOrderByCreatedAtDesc();
}
