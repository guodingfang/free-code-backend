package com.free.eval.repository;

import com.free.eval.model.document.AiEvalRun;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;
import java.util.Optional;

public interface AiEvalRunRepository extends MongoRepository<AiEvalRun, String> {

    Optional<AiEvalRun> findByRunId(String runId);

    List<AiEvalRun> findTop200ByOrderByGeneratedAtDesc();
}
