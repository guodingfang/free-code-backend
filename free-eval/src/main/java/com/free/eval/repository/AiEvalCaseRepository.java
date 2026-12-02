package com.free.eval.repository;

import com.free.eval.model.document.AiEvalCase;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;
import java.util.Optional;

public interface AiEvalCaseRepository extends MongoRepository<AiEvalCase, String> {

    List<AiEvalCase> findBySetVersionOrderByIdAsc(String setVersion);

    List<AiEvalCase> findBySetVersionAndStatusOrderByIdAsc(String setVersion, String status);

    List<AiEvalCase> findByStatusOrderByIdAsc(String status);

    List<AiEvalCase> findAllByOrderByCreatedAtDesc();

    Optional<AiEvalCase> findBySetVersionAndName(String setVersion, String name);

    long countBySetVersionAndStatus(String setVersion, String status);

    long countBySetVersion(String setVersion);
}
